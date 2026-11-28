"""Plan a learner's conversational turn, then delegate delivery to the node agent."""

from typing import Annotated, Literal, Sequence
import re
from uuid import UUID

from pydantic import BaseModel, Field

from .contract import RecentTurn
from .harness import Harness
from .provider import LlmProvider, LlmUnavailable
from .service import _extract_json

PlanStep = Annotated[str, Field(min_length=1, max_length=200, pattern=r"\S")]


class Discussion(BaseModel):
    originalQuestion: str = Field(min_length=1, max_length=2000)
    situation: str = Field(max_length=300)
    tension: str = Field(max_length=300)
    outcome: str = Field(max_length=300)
    intent: str = Field(default="", max_length=300)
    confusion: str = Field(default="", max_length=300)
    evidence: str = Field(default="", max_length=200)
    steps: list[PlanStep] = Field(default_factory=list, max_length=4)
    focus: str = Field(default="", max_length=400)
    # A completed discussion stays in history but no longer supplies the active frame.
    resolved: bool = False


class NodeContext(BaseModel):
    confusion: str = Field(default="", max_length=300)
    explanationTried: str = Field(default="", max_length=300)


class DialogueRequest(BaseModel):
    text: str = Field(min_length=1, max_length=2000)
    recent: list[RecentTurn] = Field(default_factory=list, max_length=8)
    previous: Discussion | None = None
    nodeContext: NodeContext | None = None
    requestId: UUID | None = None
    conversationId: UUID | None = None


class Decision(BaseModel):
    action: Literal["answer", "clarify", "study"]
    scope: Literal["continue", "new"]
    situation: str = Field(max_length=300)
    tension: str = Field(max_length=300)
    outcome: str = Field(max_length=300)
    focus: str = Field(min_length=1, max_length=400)
    evidence: str = Field(max_length=200)
    intent: str = Field(max_length=300)
    confusion: str = Field(max_length=300)
    steps: list[PlanStep] = Field(max_length=4)


class PlanChange(BaseModel):
    kind: Literal["intent", "tension", "core_confusion", "progress", "new_topic"]
    evidence: str = Field(min_length=2, max_length=200)
    impact: str = Field(min_length=1, max_length=300)


class NodeReply(BaseModel):
    answer: str = Field(min_length=1, max_length=12000, pattern=r"\S")
    local: NodeContext
    change: PlanChange | None = None


class DialogueResult(BaseModel):
    action: Literal["reply", "study"]
    answer: str | None = None
    goal: str | None = None
    discussion: Discussion | None = None
    nodeContext: NodeContext | None = None
    resetNode: bool = False


_WANTS_PATH = re.compile(r"系统(?:地)?(?:学习|学)|(?:学习|课程)(?:路线|路径|计划)|(?:排|制定).{0,12}(?:课|路线)")


def _plan(harness: Harness, previous: Discussion | None, text: str,
          recent: Sequence[RecentTurn] = (), change: PlanChange | None = None) -> Decision | None:
    context = {"text": text, "previous": previous.model_dump() if previous else None,
               "recent": [turn.model_dump() for turn in recent],
               "change": change.model_dump() if change else None}
    sources = [text, *(turn.text for turn in recent if turn.role == "you")]

    def parse(raw):
        decision = Decision.model_validate(_extract_json(raw))
        evidence = decision.evidence.strip()
        if not evidence or not any(evidence in source for source in sources):
            raise ValueError("Missing learner evidence")
        return decision

    try:
        return harness.invoke("planner", "dialogue-planner-v2", context, parse)
    except (ValueError, LlmUnavailable):
        harness.outcome = "planner_fallback"
        return None


def _frame(decision: Decision | None, previous: Discussion | None, original: str) -> Discussion:
    previous_values = previous.model_dump() if previous else {}
    values = {}
    for field in ("situation", "tension", "outcome", "intent", "confusion", "evidence", "steps", "focus"):
        value = getattr(decision, field) if decision else None
        if value is not None or field in previous_values:
            values[field] = value or previous_values.get(field, value)
    return Discussion(originalQuestion=previous.originalQuestion if previous else original,
                      situation=values.pop("situation", ""), tension=values.pop("tension", ""),
                      outcome=values.pop("outcome", ""), **values)


def _node(harness: Harness, request: DialogueRequest, frame: Discussion, focus: str,
          clarify: bool, local: NodeContext | None) -> NodeReply:
    context = {"text": request.text, "discussion": frame.model_dump(),
               "recent": [turn.model_dump() for turn in request.recent[-6:]],
               "local": local.model_dump() if local else None,
               "task": {"action": "clarify" if clarify else "answer", "focus": focus}}
    return harness.invoke("node", "dialogue-node-v2", context,
                          lambda raw: NodeReply.model_validate(_extract_json(raw)))


def respond(request: DialogueRequest, provider: LlmProvider, harness: Harness | None = None) -> DialogueResult:
    harness = harness or Harness(provider, request.requestId)
    previous = request.previous if request.previous and not request.previous.resolved else None
    if previous and re.fullmatch(r"(?:这个问题|这件事)(?:我)?(?:已经)?(?:解决了|想清楚了)[。！!]*", request.text.strip()):
        harness.outcome = "resolved"
        return DialogueResult(action="reply", answer="好，这个问题就到这里。",
                              discussion=previous.model_copy(update={"resolved": True}))
    wants_path = _WANTS_PATH.search(request.text)
    # Once a discussion is ongoing, the node answers first. Explicit learning requests can go straight to planning.
    decision = _plan(harness, previous, request.text, request.recent[-4:] if not request.previous else ()) \
        if previous is None or wants_path else None
    if decision and decision.action == "study" and wants_path and decision.evidence.strip() in request.text:
        harness.outcome = "study"
        return DialogueResult(action="study", goal=decision.focus[:200])

    frame = _frame(decision, previous if not decision or decision.scope == "continue" else None, request.text)
    reply = _node(harness, request, frame, frame.focus or "结合用户本轮表达回应当前卡点。",
                  bool(decision and decision.action == "clarify"), request.nodeContext if previous else None)
    local = reply.local
    reset_node = previous is None
    outcome = "local" if previous else "opened"
    change = reply.change
    if previous and change and change.evidence.strip() and change.evidence.strip() in request.text:
        # Only this observation reaches the planner. The node's private history and explanation stay local.
        revised = _plan(harness, frame, change.evidence.strip(), change=change)
        if revised and revised.action != "study":
            new_topic = change.kind == "new_topic" and revised.scope == "new"
            updated = _frame(revised, None if new_topic else frame, request.text)
            reset_node = new_topic or updated.focus != frame.focus
            local = NodeContext() if reset_node else local
            frame = updated
            outcome = "replanned"
    if harness.outcome != "planner_fallback":
        harness.outcome = outcome
    return DialogueResult(action="reply", answer=reply.answer.strip(), discussion=frame, nodeContext=local,
                          resetNode=reset_node)
