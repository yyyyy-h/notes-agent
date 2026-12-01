"""Role-scoped tool calls for formal node answers and learning plans."""

import os
import re
from dataclasses import dataclass
from math import isfinite
from threading import BoundedSemaphore
from typing import Annotated
from uuid import uuid4

import httpx
from pydantic import BaseModel, ConfigDict, Field, StringConstraints

from . import service
from .contract import Answer, Material, PlanProposal, PlanningEvidence, PrerequisiteEvidence, ReturnPoint
from .provider import LlmUnavailable
from .tool_registry import Tool, ToolExecutor, ToolRegistry


class NoteHit(Material):
    noteId: str | None = None


class PrerequisiteData(BaseModel):
    evidence: PrerequisiteEvidence
    materials: list[NoteHit] = Field(max_length=2)


class NoteData(BaseModel):
    materials: list[NoteHit] = Field(max_length=3)


class DependencyQuery(BaseModel):
    model_config = ConfigDict(extra="forbid")
    text: Annotated[str, StringConstraints(strict=True, strip_whitespace=True, min_length=1, max_length=200)]


class PrerequisiteQuery(DependencyQuery):
    text: Annotated[str, StringConstraints(strict=True, strip_whitespace=True, min_length=1, max_length=100)]


@dataclass(frozen=True)
class StudyDataContext:
    base_url: str
    capability: str


def study_data_query(path):
    def query(context, arguments, timeout):
        response = httpx.post(f"{context.base_url}/internal/study-data/{path}",
                              json=arguments.model_dump(),
                              headers={"X-Study-Data-Capability": context.capability},
                              timeout=timeout)
        response.raise_for_status()
        return response.json()

    return query


REGISTRY = ToolRegistry(
    Tool(
        name="search_notes", version=1, roles=frozenset({"dialogue_node"}),
        reason="从当前账户笔记检索本轮问题的相关材料",
        input_model=DependencyQuery, output_model=NoteData,
        handler=study_data_query("notes"),
        result_count=lambda result: len(result.materials),
    ),
    Tool(
        name="lookup_prerequisite", version=1, roles=frozenset({"ask", "dialogue_node"}),
        reason="补查答疑指出的前置缺口",
        input_model=PrerequisiteQuery, output_model=PrerequisiteData,
        handler=study_data_query("prerequisite"),
        result_count=lambda result: bool(result.evidence.name.strip()) + len(result.materials),
    ),
    Tool(
        name="lookup_planning_dependencies", version=1, roles=frozenset({"plan"}),
        reason="核对目标附近的依赖与掌握状态",
        input_model=DependencyQuery, output_model=PlanningEvidence,
        handler=study_data_query("planning-dependencies"),
        result_count=lambda result: len(result.dependencies),
    ),
)
_slots = BoundedSemaphore(8)


def study_tool_timeout():
    try:
        seconds = float(os.getenv("STUDY_TOOL_TIMEOUT_MS", "4000")) / 1000
    except ValueError:
        return 4.0
    return max(0.001, seconds) if isfinite(seconds) else 4.0


class StudyToolHarness:
    def __init__(self, role, capability, base_url):
        self._executor = ToolExecutor(
            REGISTRY, role, StudyDataContext(base_url.rstrip("/"), capability),
            max_calls=1, timeout=study_tool_timeout(), slots=_slots,
        )

    def lookup(self, tool, text):
        return self._executor.execute(tool, {"text": text})


def run(req, provider, capability):
    first = service.run(req, provider)
    base_url = os.getenv("STUDY_DATA_BASE_URL", "")
    if first.status != "ok" or not capability or not base_url:
        return first
    harness = StudyToolHarness(req.role, capability, base_url)
    original = first.payload
    if isinstance(original, Answer):
        query = original.lookup_prerequisite
        if not query or query.strip().casefold() == req.facts.term.name.strip().casefold():
            return first
        data, trace = harness.lookup("lookup_prerequisite", query)
    elif isinstance(original, PlanProposal):
        data, trace = harness.lookup("lookup_planning_dependencies", original.goal)
    else:
        return first
    fallback = first.model_copy(update={"tool_trace": trace})
    if data is None:
        return fallback

    if isinstance(data, PrerequisiteData):
        point = req.facts.return_point
        if point is None and data.evidence.name and req.facts.question:
            match = re.search(r"第\s*([1-6一二三四五六])\s*步", req.facts.question)
            step = "123456一二三四五六".index(match[1]) % 6 + 1 if match else None
            point = ReturnPoint(id=uuid4(), question=req.facts.question, stepNumber=step, prerequisite=query)
        facts = req.facts.model_copy(update={
            "prerequisite_evidence": data.evidence, "return_point": point,
            "materials": [*req.facts.materials, *data.materials][:8],
        })
    else:
        facts = req.facts.model_copy(update={"planning_evidence": data})
    try:
        revised = service.run(req.model_copy(update={"facts": facts}), provider)
    except (LlmUnavailable, ValueError):
        return fallback
    calls = [*first.model_calls, *revised.model_calls]
    fallback = fallback.model_copy(update={"model_calls": calls})
    revised = revised.model_copy(update={"model_calls": calls})
    if revised.status != "ok":
        return fallback
    if isinstance(original, PlanProposal):
        if not isinstance(revised.payload, PlanProposal) or revised.payload.goal.strip().casefold() != original.goal.strip().casefold():
            return fallback
        return revised.model_copy(update={"tool_trace": {**trace, "used": True}, "baseline_plan": original})
    if not isinstance(revised.payload, Answer) or not revised.payload.answer.strip():
        return fallback
    answer = revised.payload.model_copy(update={
        "node_correction": revised.payload.node_correction or original.node_correction,
        "preference_signal": revised.payload.preference_signal or original.preference_signal,
        "resume_evidence": original.resume_evidence,
    })
    return revised.model_copy(update={"payload": answer, "tool_trace": {**trace, "used": True},
                                      "expanded_prerequisite": query, "graph_match": bool(data.evidence.name),
                                      "tool_materials": [item.model_dump() for item in data.materials]})
