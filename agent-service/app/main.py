"""Agent 服务入口。

对内提供教学模型调用和教学现场持久化。
"""

from __future__ import annotations

import os

from fastapi import Depends, FastAPI, Header, HTTPException
from fastapi.responses import JSONResponse
from pydantic import BaseModel, Field

from . import note_tool, prompts, service, tool_harness
from .contract import AgentRequest, AgentResponse
from .embedding import EmbeddingUnavailable, SiliconFlowEmbedding
from .provider import DeepSeekProvider, LlmProvider, LlmUnavailable
from .study_workflow import WorkflowError
from .teaching_api import gateway_owner, router as teaching_router

app = FastAPI(title="notes-agent agent-service", version="0.1.0")
app.include_router(teaching_router)


@app.exception_handler(WorkflowError)
async def workflow_error(_request, error: WorkflowError):
    return JSONResponse(status_code=error.status, content={"code": error.code, "message": error.message})


class EmbedRequest(BaseModel):
    texts: list[str] = Field(min_length=1, max_length=64)


class EmbedResponse(BaseModel):
    vectors: list[list[float]]
    model: str
    dim: int


def get_provider() -> LlmProvider:
    return DeepSeekProvider.from_env()


@app.get("/v1/health")
def health() -> dict[str, object]:
    return {
        "status": "UP",
        "prompts": {
            "proposer": prompts.PROPOSER_VERSION,
            "judge": prompts.JUDGE_VERSION,
            "rubric": prompts.RUBRIC_VERSION,
            "plan": prompts.PLAN_VERSION,
            "ask": prompts.ASK_VERSION,
            "audit": prompts.AUDIT_VERSION,
            "note": prompts.NOTE_VERSION,
        },
        "model": os.environ.get("LLM_MODEL", "deepseek-flash"),
    }


@app.post("/v1/teach", response_model=AgentResponse)
def teach(req: AgentRequest, provider: LlmProvider = Depends(get_provider)) -> AgentResponse:
    return service.run(req.model_copy(update={"role": "proposer"}), provider)


@app.post("/v1/note", response_model=AgentResponse, dependencies=[Depends(gateway_owner)])
def note(req: note_tool.NoteRequest, provider: LlmProvider = Depends(get_provider)) -> AgentResponse:
    return note_tool.run(req, provider)


@app.post("/v1/audit", response_model=AgentResponse)
def audit(req: AgentRequest, provider: LlmProvider = Depends(get_provider)) -> AgentResponse:
    return service.run(req.model_copy(update={"role": "audit"}), provider)


@app.post("/v1/embed", response_model=EmbedResponse)
def embed(request: EmbedRequest) -> EmbedResponse:
    """文本 → 向量。Java 负责把向量存进 pgvector；这里不碰数据库。"""
    try:
        result = SiliconFlowEmbedding.from_env().embed(request.texts)
    except EmbeddingUnavailable as exc:
        raise HTTPException(status_code=503, detail=str(exc)) from exc
    return EmbedResponse(vectors=result.vectors, model=result.model, dim=result.dim)


@app.post("/v1/ask", response_model=AgentResponse)
def ask(req: AgentRequest, provider: LlmProvider = Depends(get_provider),
        x_study_data_capability: str | None = Header(default=None)) -> AgentResponse:
    return tool_harness.run(req.model_copy(update={"role": "ask"}), provider, x_study_data_capability)


@app.post("/v1/plan", response_model=AgentResponse)
def plan(req: AgentRequest, provider: LlmProvider = Depends(get_provider),
         x_study_data_capability: str | None = Header(default=None)) -> AgentResponse:
    return tool_harness.run(req.model_copy(update={"role": "plan"}), provider, x_study_data_capability)


@app.post("/v1/judge", response_model=AgentResponse)
def judge(req: AgentRequest, provider: LlmProvider = Depends(get_provider)) -> AgentResponse:
    return service.run(req.model_copy(update={"role": "judge"}), provider)


__all__ = ["app", "LlmUnavailable"]
