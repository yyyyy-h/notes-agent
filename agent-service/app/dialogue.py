"""Plan a learner's conversational turn, then delegate delivery to the node agent."""

from typing import Annotated, Literal, Sequence
from datetime import date, datetime, timedelta, timezone
import re
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field

from .contract import (LearningIntent, LearningPreferences, NodeCorrection, NodeUnderstanding, PreferenceSignal,
                       RecentTurn, ReturnPoint, TeachingTask)
from .harness import Harness, Invocation
from .provider import LlmProvider, LlmUnavailable
from .service import _extract_json
from .tool_harness import NoteData, NoteQuery, NoteReadQuery
from .web_search import WebQuery, WebReference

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


class StudyNodeFacts(BaseModel):
    name: str = Field(min_length=1, max_length=200)
    phase: str
    definition: str | None = None
    explanation: str | None = None
    task: TeachingTask | None = None
    understanding: NodeUnderstanding | None = None
    returnPoint: ReturnPoint | None = None
    newTermsRemaining: int = 0
    previousLessonAvailable: bool = False
    canDraftCurrent: bool = False


class NodeModelSettings(BaseModel):
    model: Literal["deepseek-flash", "deepseek-v4-pro"]
    thinking: bool
    temperature: float | None = Field(default=None, ge=0, le=2)
    reasoningEffort: Literal["low", "high", "max"] | None = None


class DialogueRequest(BaseModel):
    text: str = Field(min_length=1, max_length=5000)
    recent: list[DialogueTurn | RecentTurn] = Field(default_factory=list)
    previous: Discussion | None = None
    nodeContext: NodeContext | None = None
    requestId: UUID | None = None
    conversationId: UUID | None = None
    topicId: UUID | None = None
    nodeScopeId: UUID | None = None
    sourceMessageId: UUID | None = None
    learning_preferences: LearningPreferences | None = None
    studyNode: StudyNodeFacts | None = None
    localDate: date | None = None
    timeZone: str = "UTC"
    nodeModel: NodeModelSettings | None = None
    userMemory: list[dict] = Field(default_factory=list, max_length=40)
    personalNotesAvailable: bool = False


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


class MemorySignal(BaseModel):
    kind: Literal["preference", "constraint", "interest", "tendency", "recent"]
    content: str = Field(min_length=1, max_length=500)
    evidence: str = Field(min_length=2, max_length=240)
    explicit: bool = False


class NodeReply(BaseModel):
    answer: str = Field(min_length=1, max_length=12000, pattern=r"\S")
    approach: str | None = Field(default=None, max_length=180)
    local: NodeContext
    change: PlanChange | None = None
    correction: NodeCorrection | None = None
    preferenceSignal: PreferenceSignal | None = None
    memorySignal: MemorySignal | None = None
    memoryNoteIds: list[UUID] = Field(default_factory=list, max_length=3)
    newTerms: list[PlanStep] = Field(default_factory=list, max_length=5)
    resumeEvidence: str | None = Field(default=None, max_length=120)


class NoteLookup(BaseModel):
    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)
    searchNotes: Annotated[str, Field(min_length=1, max_length=200)] | NoteQuery


class NoteReadLookup(BaseModel):
    model_config = ConfigDict(extra="forbid")
    readNotes: NoteReadQuery


class PrerequisiteLookup(BaseModel):
    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)
    lookupPrerequisite: str = Field(min_length=1, max_length=100)
    evidence: str = Field(min_length=2, max_length=200)


class StudyAction(BaseModel):
    model_config = ConfigDict(extra="forbid")
    studyAction: Literal["note_current", "note_previous", "note_conversation", "teach", "recite", "confirm", "advance", "retry"]
    evidence: str = Field(min_length=1, max_length=200)


class WebLookup(BaseModel):
    model_config = ConfigDict(extra="forbid")
    web_search: WebQuery


class DialogueResult(BaseModel):
    action: Literal["reply", "study", "workflow"]
    answer: str | None = None
    approach: str | None = None
    goal: str | None = None
    studyIntent: LearningIntent | None = None
    discussion: Discussion | None = None
    nodeContext: NodeContext | None = None
    correction: NodeCorrection | None = None
    preferenceSignal: PreferenceSignal | None = None
    memorySignal: MemorySignal | None = None
    resetNode: bool = False
    usage: list[Invocation] = Field(default_factory=list)
    materialReferences: list[dict[str, str]] = Field(default_factory=list)
    webReferences: list[WebReference] = Field(default_factory=list)
    toolTrace: dict | None = None
    studyAction: str | None = None
    newTerms: list[str] = Field(default_factory=list)
    resumeEvidence: str | None = None
    expandedPrerequisite: str | None = None


def _plan(harness: Harness, previous: Discussion | None, text: str,
          recent: Sequence[RecentTurn] = (), change: PlanChange | None = None,
          preferences: LearningPreferences | None = None, user_memory: Sequence[dict] = ()) -> Decision | None:
    context = {"text": text, "previous": previous.model_dump(mode="json") if previous else None,
               "recent": [turn.model_dump(exclude={"id"}) for turn in recent],
               "change": change.model_dump() if change else None}
    if preferences:
        context["learning_preferences"] = preferences.model_dump(exclude_defaults=True)
    if user_memory:
        context["user_memory"] = user_memory
    sources = [text, *(turn.text for turn in recent if turn.role == "you")]

    def parse(raw):
        decision = Decision.model_validate(_extract_json(raw))
        evidence = decision.evidence.strip()
        if not evidence or not any(evidence in source for source in sources):
            raise ValueError("Missing learner evidence")
        return decision

    try:
        return harness.invoke("planner", "dialogue-planner-v6", context, parse)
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
        return Discussion(originalQuestion=request.text[:2000], situation="", tension="", outcome="")
    values = decision.model_dump(exclude={"action", "scope"})
    values["evidence"] = decision.evidence.strip()
    return Discussion(originalQuestion=request.text[:2000], **values,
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
          understanding: NodeUnderstanding | None = None, note_search=None, prerequisite_search=None,
          web_search=None, note_read=None):
    recent, recalled, memory_trace = memory if memory else (
        [turn.model_dump(exclude={"id"}) for turn in request.recent], [], {})
    context = {"text": request.text, "discussion": frame.model_dump(mode="json"),
               "recent": [{key: turn[key] for key in ("role", "text")} for turn in recent],
               "local": local.model_dump() if local else None,
               "task": {"action": "clarify" if clarify else "answer", "focus": focus},
               "can_search_web": web_search is not None}
    if recalled:
        context["recalled"] = recalled
    if understanding:
        context["confirmed_understanding"] = understanding.model_dump(mode="json")
    if request.learning_preferences:
        context["learning_preferences"] = request.learning_preferences.model_dump(exclude_defaults=True)
    if request.userMemory:
        context["user_memory"] = request.userMemory

    if note_search:
        context["can_search_notes"] = True
        if request.personalNotesAvailable:
            context["can_search_personal_notes"] = True
        today = request.localDate or datetime.now(timezone.utc).date()
        week_start = today - timedelta(days=today.weekday())
        context["note_search_calendar"] = {
            "today": today.isoformat(), "tomorrow": (today + timedelta(days=1)).isoformat(),
            "yesterday": (today - timedelta(days=1)).isoformat(),
            "this_week_start": week_start.isoformat(), "last_week_start": (week_start - timedelta(days=7)).isoformat(),
            "recent_start": (today - timedelta(days=6)).isoformat(),
            "time_zone": request.timeZone,
        }
    can_draft_conversation = bool(request.conversationId and request.sourceMessageId
                                  and any(turn.role == "agent" for turn in request.recent))
    if can_draft_conversation:
        context["can_draft_conversation"] = True
    study_node = request.studyNode
    if study_node:
        context["study_node"] = study_node.model_dump(mode="json", exclude_none=True, exclude={"understanding"})
        if study_node.understanding:
            context["confirmed_understanding"] = study_node.understanding.model_dump(mode="json")
        if prerequisite_search:
            context["can_lookup_prerequisite"] = True

    def parse(raw, allow_lookup=False, allow_read=False):
        # Some providers emit real line breaks inside the Markdown answer string.
        payload = _extract_json(raw, strict=False)
        if isinstance(payload, dict) and "readNotes" in payload:
            if not allow_read:
                raise ValueError("Note pages are unavailable")
            return NoteReadLookup.model_validate(payload)
        if isinstance(payload, dict) and "studyAction" in payload:
            if not allow_lookup:
                raise ValueError("Study action is unavailable")
            action = StudyAction.model_validate(payload)
            evidence = action.evidence.strip()
            if not evidence or evidence not in request.text:
                raise ValueError("Study action needs user evidence")
            if action.studyAction == "note_conversation" and can_draft_conversation:
                return action
            if not study_node:
                raise ValueError("Study action is unavailable")
            phases = {"teach": "queued", "recite": "explained", "confirm": "judging",
                      "advance": "confirmed", "retry": "blocked"}
            permitted = {"note_current": study_node.canDraftCurrent,
                         "note_previous": study_node.previousLessonAvailable}
            if not permitted.get(
                action.studyAction, phases.get(action.studyAction) == study_node.phase
            ):
                raise ValueError("Study action is not supported by current phase or user evidence")
            return action
        if isinstance(payload, dict) and "searchNotes" in payload:
            if not allow_lookup or not note_search:
                raise ValueError("Note search is unavailable or already used")
            lookup = NoteLookup.model_validate(payload)
            if (isinstance(lookup.searchNotes, NoteQuery) and lookup.searchNotes.scope == "personal"
                    and not request.personalNotesAvailable):
                raise ValueError("No personal notebooks are enabled")
            return lookup
        if isinstance(payload, dict) and "web_search" in payload:
            if not allow_lookup or not web_search:
                raise ValueError("Web search is unavailable or already used")
            return WebLookup.model_validate(payload)
        if isinstance(payload, dict) and "lookupPrerequisite" in payload:
            if not allow_lookup or not study_node or not prerequisite_search:
                raise ValueError("Prerequisite search is unavailable or already used")
            lookup = PrerequisiteLookup.model_validate(payload)
            learner_texts = [request.text, *(turn.text for turn in request.recent if turn.role == "you")]
            if (lookup.lookupPrerequisite.casefold() == study_node.name.strip().casefold()
                    or not any(lookup.evidence in text for text in learner_texts)):
                raise ValueError("Prerequisite lookup needs learner evidence and a different concept")
            return lookup
        if isinstance(payload, dict) and "preferenceSignal" in payload:
            try:
                signal = PreferenceSignal.model_validate(payload.pop("preferenceSignal"))
                if signal.grounded(request.text):
                    payload["preferenceSignal"] = signal
            except ValueError:
                pass
        if isinstance(payload, dict) and "memorySignal" in payload:
            try:
                signal = MemorySignal.model_validate(payload.pop("memorySignal"))
                if signal.evidence.strip() and signal.evidence.strip() in request.text:
                    payload["memorySignal"] = signal
            except ValueError:
                pass
        return NodeReply.model_validate(payload)

    version = "dialogue-node-v19"
    reply = harness.invoke("node", version, context, lambda raw: parse(raw, True),
                           memory_trace=memory_trace)
    if not isinstance(reply, (NoteLookup, PrerequisiteLookup, WebLookup)):
        return reply, [], [], None

    context.update(can_search_notes=False, can_search_personal_notes=False, can_lookup_prerequisite=False, can_search_web=False)
    if isinstance(reply, WebLookup):
        if harness.on_stage:
            harness.on_stage("web_search")
        data, trace = web_search(reply.web_search)
        hits = data.results if data else []
        trace = {**trace, "used": bool(hits), "requestedCount": reply.web_search.count}
        harness.invocations[-1].context["tool_call"] = trace
        context["web_results"] = {"status": trace["status"], "results": [item.model_dump() for item in hits]}
        answer = harness.invoke("node", version, context, parse, memory_trace=memory_trace)
        return answer, [], [WebReference(title=item.title, url=item.url) for item in hits], trace

    if isinstance(reply, NoteLookup):
        if harness.on_stage:
            harness.on_stage("search_notes")
        data, trace = note_search(reply.searchNotes)
        if isinstance(reply.searchNotes, NoteQuery):
            if reply.searchNotes.range:
                trace["noteRange"] = reply.searchNotes.range.model_dump(mode="json")
            if reply.searchNotes.count is not None:
                trace["requestedCount"] = reply.searchNotes.count
    else:
        if harness.on_stage:
            harness.on_stage("lookup_prerequisite")
        data, trace = prerequisite_search(reply.lookupPrerequisite)
    evidence = data.evidence if data and isinstance(reply, PrerequisiteLookup) else None
    materials = data.materials if data else []
    trace = {**trace, "used": bool(materials or evidence)}
    if evidence and evidence.name:
        trace["prerequisite"] = evidence.name
    harness.invocations[-1].context["tool_call"] = trace
    context["note_search"] = {
        "status": trace["status"],
        "materials": [item.model_dump(include={"source", "text", "createdAt", "updatedAt", "noteId", "truncated", "summary"},
                                      exclude_none=True) for item in materials],
        "prerequisite": evidence.model_dump() if evidence else None,
    }
    if data and isinstance(data, NoteData):
        context["note_search"]["hasMore"] = data.hasMore
        if data.recentMemory:
            context["note_search"]["recentMemory"] = data.recentMemory
    if isinstance(lookup := trace.get("noteRange"), dict):
        context["note_search"]["range"] = lookup
    note_ids = {item.noteId for item in materials if item.noteId}
    context["can_read_notes"] = bool(note_read and isinstance(reply, NoteLookup) and note_ids)
    reply = harness.invoke("node", version, context,
                           lambda raw: parse(raw, allow_read=context["can_read_notes"]), memory_trace=memory_trace)
    if isinstance(reply, NoteReadLookup):
        if any(str(item.noteId) not in note_ids for item in reply.readNotes.notes):
            context["note_pages"] = {"status": "invalid", "notes": []}
        else:
            if harness.on_stage:
                harness.on_stage("read_notes")
            pages, page_trace = note_read(reply.readNotes)
            harness.invocations[-1].context["tool_call"] = page_trace
            context["note_pages"] = {"status": page_trace["status"],
                                     "notes": pages.model_dump(mode="json")["notes"] if pages else []}
        context["can_read_notes"] = False
        reply = harness.invoke("node", version, context, parse, memory_trace=memory_trace)
    references = [{"noteId": item.noteId, "title": item.source} for item in materials if item.noteId]
    if isinstance(data, NoteData) and isinstance(reply, NodeReply):
        chosen = {str(note) for note in reply.memoryNoteIds}
        references.extend({"noteId": item["noteId"], "title": item["noteTitle"]}
                          for item in data.recentMemory if item.get("noteId") in chosen and item.get("noteTitle"))
    return reply, references, [], trace


def respond(request: DialogueRequest, provider: LlmProvider, harness: Harness | None = None,
            load_memory=None, understanding: NodeUnderstanding | None = None, note_search=None,
            prerequisite_search=None, web_search=None, note_read=None) -> DialogueResult:
    harness = harness or Harness(provider, request.requestId)
    previous = request.previous if request.previous and not request.previous.resolved else None
    formal = request.studyNode is not None and request.studyNode.phase != "discussion"
    if not formal and previous and re.fullmatch(r"(?:这个问题|这件事)(?:我)?(?:已经)?(?:解决了|想清楚了)[。！!]*", request.text.strip()):
        harness.outcome = "resolved"
        return DialogueResult(action="reply", answer="好，这个问题就到这里。",
                              discussion=previous.model_copy(update={"resolved": True}))
    decision = _plan(harness, previous, request.text, request.recent,
                     preferences=request.learning_preferences, user_memory=request.userMemory) \
        if previous is None and not formal else None

    frame = previous if previous else _open_frame(harness, request, decision)
    reply, references, web_references, tool_trace = _node(
        harness, request, frame, frame.focus or "结合用户本轮表达回应当前卡点。",
        bool(decision and decision.action == "clarify"), request.nodeContext if previous else None,
        load_memory() if load_memory else None, understanding if previous else None,
        note_search, prerequisite_search, web_search, note_read,
    )
    if isinstance(reply, StudyAction):
        harness.outcome = "workflow"
        return DialogueResult(action="workflow", studyAction=reply.studyAction)
    local = reply.local
    signal = reply.preferenceSignal
    correction = reply.correction
    if correction:
        quote = correction.evidence.strip()
        correction = correction.model_copy(update={"evidence": quote}) if len(quote) >= 2 and quote in request.text else None
    reset_node = previous is None and not formal
    outcome = "local" if previous else "opened"
    change = reply.change
    if correction and change and change.kind in ("core_confusion", "progress"):
        evidence = change.evidence.strip()
        if evidence in correction.evidence or correction.evidence in evidence:
            change = None
    if not formal and change and change.evidence.strip() and change.evidence.strip() in request.text \
            and (previous is not None or change.kind == "study"):
        # The planner sees only the grounded feedback and the shared discussion frame.
        revised = _plan(harness, frame, change.evidence.strip(), change=change,
                        preferences=request.learning_preferences, user_memory=request.userMemory)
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
            return DialogueResult(action="study", goal=revised.focus[:200], studyIntent=intent, preferenceSignal=signal)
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
    new_terms = []
    if formal and request.studyNode:
        known_name = request.studyNode.name.casefold()
        new_terms = [name for name in dict.fromkeys(reply.newTerms)
                     if name.casefold() != known_name and name in reply.answer][:request.studyNode.newTermsRemaining]
    cited = {item["noteId"] for item in references}
    selected = {str(note) for note in reply.memoryNoteIds}
    for item in request.userMemory:
        note_id = item.get("noteId")
        if note_id in selected and note_id not in cited and item.get("noteTitle"):
            references.append({"noteId": note_id, "title": item["noteTitle"]})
            cited.add(note_id)
    return DialogueResult(action="reply", answer=reply.answer.strip(), approach=reply.approach,
                          discussion=frame, nodeContext=local,
                          resetNode=reset_node, correction=correction, preferenceSignal=signal, memorySignal=reply.memorySignal,
                          materialReferences=references, webReferences=web_references, toolTrace=tool_trace, newTerms=new_terms,
                          resumeEvidence=reply.resumeEvidence,
                          expandedPrerequisite=tool_trace.get("prerequisite") if tool_trace else None)
