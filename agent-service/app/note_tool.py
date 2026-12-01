"""Prepare a draft for the gateway to commit after an explicit user request."""

from threading import BoundedSemaphore
from typing import Literal

from pydantic import model_validator

from . import service
from .contract import AgentRequest, AgentResponse, ErrorBody, NoteResult
from .tool_registry import Tool, ToolExecutor, ToolRegistry


class NoteRequest(AgentRequest):
    role: Literal["note"]

    @model_validator(mode="after")
    def require_explanation(self):
        if not (self.facts.explanation or "").strip():
            raise ValueError("笔记草稿需要讲解原文")
        return self


def prepare_draft(provider, request, _timeout):
    return service.run(request, provider)


def count_draft(response):
    if response.status == "ok" and isinstance(response.payload, NoteResult):
        return 1
    return None


_registry = ToolRegistry(Tool(
    name="prepare_note_draft", version=1, roles=frozenset({"user_note_request"}),
    reason="按用户请求整理当前讲解",
    input_model=NoteRequest, output_model=AgentResponse,
    handler=prepare_draft, result_count=count_draft,
))
_slots = BoundedSemaphore(8)


def run(req: NoteRequest, provider) -> AgentResponse:
    executor = ToolExecutor(_registry, "user_note_request", provider, max_calls=1, slots=_slots)
    result, trace = executor.execute("prepare_note_draft", req)
    if trace["status"] == "ok":
        trace["used"] = True
        return result.model_copy(update={"tool_trace": trace})
    if result is not None and result.status != "ok":
        return result.model_copy(update={"tool_trace": trace})
    return AgentResponse(
        request_id=req.request_id, status="unavailable", tool_trace=trace,
        error=ErrorBody(code="NOTE_TOOL_UNAVAILABLE", message="暂时无法生成笔记草稿，请重试"),
    )
