"""Agent 服务入口。

只暴露 5 个端点，不含业务状态；所有落库与规则判定都在 Java 内核。
"""

from __future__ import annotations

import os

from fastapi import Depends, FastAPI

from . import prompts, service
from .contract import AgentRequest, AgentResponse
from .provider import DeepSeekProvider, LlmProvider, LlmUnavailable

app = FastAPI(title="notes-agent agent-service", version="0.1.0")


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
        },
        "model": os.environ.get("LLM_MODEL", "deepseek-flash"),
    }


@app.post("/v1/teach", response_model=AgentResponse)
def teach(req: AgentRequest, provider: LlmProvider = Depends(get_provider)) -> AgentResponse:
    return service.run(req.model_copy(update={"role": "proposer"}), provider)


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
