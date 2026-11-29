"""Plan a learner's conversational turn, then delegate delivery to the node agent."""

from typing import Annotated, Literal, Sequence
import re
from uuid import UUID

from pydantic import BaseModel, Field

from .contract import LearningIntent, NodeCorrection, NodeUnderstanding, RecentTurn
from .harness import Harness, Invocation
from .provider import LlmProvider, LlmUnavailable
from .service import _extract_json

PlanStep = Annotated[str, Field(min_length=1, max_length=200, pattern=r"\S")]


class IntentRevision(BaseModel):
    id: UUID
    version: int = Field(ge=1)
    parent_id: UUID | None = None
    source_message_id: UUID | None = None
    reason: Literal["opened", "intent", "tension", "core_confusion", "new_topic"]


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
    intentRevision: IntentRevision | None = None
    # A completed discussion stays in history but no longer supplies the active frame.
    resolved: bool = False


class NodeContext(BaseModel):
    confusion: str = Field(default="", max_length=300)
    explanationTried: str = Field(default="", max_length=300)


class DialogueTurn(RecentTurn):
    text: str = Field(min_length=1)
    id: UUID | None = None


class DialogueRequest(BaseModel):
    text: str = Field(min_length=1, max_length=2000)
    recent: list[DialogueTurn | RecentTurn] = Field(default_factory=list)
    previous: Discussion | None = None
    nodeContext: NodeContext | None = None
    requestId: UUID | None = None
    conversationId: UUID | None = None
    topicId: UUID | None = None
    nodeScopeId: UUID | None = None
    sourceMessageId: UUID | None = None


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
    kind: Literal["intent", "tension", "core_confusion", "progress", "new_topic", "study"]
    evidence: str = Field(min_length=2, max_length=200)
    impact: str = Field(min_length=1, max_length=300)


class NodeReply(BaseModel):
    answer: str = Field(min_length=1, max_length=12000, pattern=r"\S")
    local: NodeContext
    change: PlanChange | None = None
    correction: NodeCorrection | None = None


class DialogueResult(BaseModel):
    action: Literal["reply", "study"]
    answer: str | None = None
    goal: str | None = None
    studyIntent: LearningIntent | None = None
    discussion: Discussion | None = None
    nodeContext: NodeContext | None = None
    correction: NodeCorrection | None = None
    resetNode: bool = False
    usage: list[Invocation] = Field(default_factory=list)


def _plan(harness: Harness, previous: Discussion | None, text: str,
          recent: Sequence[RecentTurn] = (), change: PlanChange | None = None) -> Decision | None:
    context = {"text": text, "previous": previous.model_dump(mode="json") if previous else None,
               "recent": [turn.model_dump(exclude={"id"}) for turn in recent],
               "change": change.model_dump() if change else None}
    sources = [text, *(turn.text for turn in recent if turn.role == "you")]

    def parse(raw):
        decision = Decision.model_validate(_extract_json(raw))
        evidence = decision.evidence.strip()
        if not evidence or not any(evidence in source for source in sources):
            raise ValueError("Missing learner evidence")
        return decision

    try:
        return harness.invoke("planner", "dialogue-planner-v4", context, parse)
    except (ValueError, LlmUnavailable):
        harness.outcome = "planner_fallback"
        return None


def _revision(harness: Harness, request: DialogueRequest, evidence: str, reason,
              prior: IntentRevision | None = None) -> IntentRevision:
    source = request.sourceMessageId if evidence in request.text else next(
        (turn.id for turn in reversed(request.recent)
         if isinstance(turn, DialogueTurn) and turn.id and turn.role == "you" and evidence in turn.text),
        None,
    )
    return IntentRevision(id=harness.request_id, parent_id=prior.id if prior else None,
                          version=prior.version + 1 if prior else 1, reason=reason, source_message_id=source)


def _open_frame(harness: Harness, request: DialogueRequest, decision: Decision | None,
                reason: Literal["opened", "new_topic"] = "opened") -> Discussion:
    if not decision:
        return Discussion(originalQuestion=request.text, situation="", tension="", outcome="")
    values = decision.model_dump(exclude={"action", "scope"})
    values["evidence"] = decision.evidence.strip()
    return Discussion(originalQuestion=request.text, **values,
                      intentRevision=_revision(harness, request, values["evidence"], reason))


def _revise_frame(harness: Harness, request: DialogueRequest, frame: Discussion,
                  change: PlanChange, decision: Decision) -> Discussion:
    if change.kind == "new_topic":
        return _open_frame(harness, request, decision, "new_topic") if decision.scope == "new" else frame

    allowed = {"intent": ("intent", "outcome"), "tension": ("tension",), "core_confusion": ("confusion",)}
    updates = {field: getattr(decision, field) for field in allowed.get(change.kind, ())
               if getattr(decision, field).strip() and getattr(decision, field) != getattr(frame, field)}
    if updates:
        evidence = decision.evidence.strip()
        updates.update(evidence=evidence, intentRevision=_revision(harness, request, evidence,
                                                                   change.kind, frame.intentRevision))
    return frame.model_copy(update={**updates, "focus": decision.focus, "steps": decision.steps})


def _node(harness: Harness, request: DialogueRequest, frame: Discussion, focus: str,
          clarify: bool, local: NodeContext | None, memory=None,
          understanding: NodeUnderstanding | None = None) -> NodeReply:
    recent, recalled, memory_trace = memory if memory else (
        [turn.model_dump(exclude={"id"}) for turn in request.recent], [], {})
    context = {"text": request.text, "discussion": frame.model_dump(mode="json"),
               "recent": [{key: turn[key] for key in ("role", "text")} for turn in recent],
               "local": local.model_dump() if local else None,
               "task": {"action": "clarify" if clarify else "answer", "focus": focus}}
    if recalled:
        context["recalled"] = recalled
    if understanding:
        context["confirmed_understanding"] = understanding.model_dump(mode="json")
    return harness.invoke("node", "dialogue-node-v6", context,
                          lambda raw: NodeReply.model_validate(_extract_json(raw)), memory_trace=memory_trace)


def respond(request: DialogueRequest, provider: LlmProvider, harness: Harness | None = None,
            load_memory=None, understanding: NodeUnderstanding | None = None) -> DialogueResult:
    harness = harness or Harness(provider, request.requestId)
    previous = request.previous if request.previous and not request.previous.resolved else None
    if previous and re.fullmatch(r"(?:这个问题|这件事)(?:我)?(?:已经)?(?:解决了|想清楚了)[。！!]*", request.text.strip()):
        harness.outcome = "resolved"
        return DialogueResult(action="reply", answer="好，这个问题就到这里。",
                              discussion=previous.model_copy(update={"resolved": True}))
    decision = _plan(harness, previous, request.text, request.recent) \
        if previous is None else None

    frame = previous if previous else _open_frame(harness, request, decision)
    reply = _node(harness, request, frame, frame.focus or "结合用户本轮表达回应当前卡点。",
                  bool(decision and decision.action == "clarify"), request.nodeContext if previous else None,
                  load_memory() if load_memory else None, understanding if previous else None)
    local = reply.local
    correction = reply.correction
    if correction:
        quote = correction.evidence.strip()
        correction = correction.model_copy(update={"evidence": quote}) if len(quote) >= 2 and quote in request.text else None
    reset_node = previous is None
    outcome = "local" if previous else "opened"
    change = reply.change
    if correction and change and change.kind in ("core_confusion", "progress"):
        evidence = change.evidence.strip()
        if evidence in correction.evidence or correction.evidence in evidence:
            change = None
    if change and change.evidence.strip() and change.evidence.strip() in request.text \
            and (previous is not None or change.kind == "study"):
        # The planner sees only the grounded feedback and the shared discussion frame.
        revised = _plan(harness, frame, change.evidence.strip(), change=change)
        if change.kind == "study" and revised and revised.action == "study":
            harness.outcome = "study"
            shared = frame
            if (previous and revised.scope == "new") or frame.intentRevision is None:
                shared = _open_frame(harness, request, revised, "new_topic" if previous else "opened")
            revision = shared.intentRevision
            intent = LearningIntent(
                **shared.model_dump(include={"originalQuestion", "intent", "tension", "confusion", "outcome", "evidence"}),
                requestEvidence=change.evidence.strip(),
                revisionId=revision.id if revision else None,
                version=revision.version if revision else None,
                sourceMessageId=revision.source_message_id if revision else None,
            )
            return DialogueResult(action="study", goal=revised.focus[:200], studyIntent=intent)
        if change.kind != "study" and revised and revised.action != "study":
            new_topic = change.kind == "new_topic" and revised.scope == "new"
            updated = _revise_frame(harness, request, frame, change, revised)
            reset_node = new_topic or updated.focus != frame.focus
            local = NodeContext() if reset_node else local
            frame = updated
            outcome = "replanned"
    if harness.outcome != "planner_fallback":
        harness.outcome = outcome
    if correction:
        local = local.model_copy(update={"confusion": correction.blocker})
    return DialogueResult(action="reply", answer=reply.answer.strip(), discussion=frame, nodeContext=local,
                          resetNode=reset_node, correction=correction)
