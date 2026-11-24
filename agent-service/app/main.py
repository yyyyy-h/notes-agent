"""Agent 服务入口。

只暴露 5 个端点，不含业务状态；所有落库与规则判定都在 Java 内核。
"""

from __future__ import annotations

import os

from fastapi import Depends, FastAPI, HTTPException
from pydantic import BaseModel, Field

from . import prompts, service
from .contract import AgentRequest, AgentResponse
from .embedding import EmbeddingUnavailable, SiliconFlowEmbedding
from .provider import DeepSeekProvider, LlmProvider, LlmUnavailable

app = FastAPI(title="notes-agent agent-service", version="0.1.0")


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


@app.post("/v1/note", response_model=AgentResponse)
def note(req: AgentRequest, provider: LlmProvider = Depends(get_provider)) -> AgentResponse:
    return service.run(req.model_copy(update={"role": "note"}), provider)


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
def ask(req: AgentRequest, provider: LlmProvider = Depends(get_provider)) -> AgentResponse:
    return service.run(req.model_copy(update={"role": "ask"}), provider)


@app.post("/v1/plan", response_model=AgentResponse)
def plan(req: AgentRequest, provider: LlmProvider = Depends(get_provider)) -> AgentResponse:
    return service.run(req.model_copy(update={"role": "plan"}), provider)


@app.post("/v1/judge", response_model=AgentResponse)
def judge(req: AgentRequest, provider: LlmProvider = Depends(get_provider)) -> AgentResponse:
    return service.run(req.model_copy(update={"role": "judge"}), provider)


__all__ = ["app", "LlmUnavailable"]
