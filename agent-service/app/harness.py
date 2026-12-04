"""Shared execution, repair and request tracing for the conversational agents."""

from dataclasses import dataclass
from time import monotonic
from typing import Callable, TypeVar
from uuid import UUID, uuid4

from .context_budget import prepare_input
from .prompts import _read
from .provider import LlmProvider, LlmUnavailable

T = TypeVar("T")


@dataclass(frozen=True)
class Invocation:
    role: str
    prompt_version: str
    model: str
    attempt: int
    elapsed_ms: int
    tokens_in: int
    tokens_out: int
    status: str
    cached_tokens: int | None
    context: dict


class Harness:
    def __init__(self, provider: LlmProvider, request_id: UUID | None = None,
                 on_stage: Callable[[str], None] | None = None, *, node_provider: LlmProvider | None = None):
        self.provider = provider
        self.node_provider = node_provider
        self.request_id = request_id or uuid4()
        self.invocations: list[Invocation] = []
        self.outcome = "failed"
        self.on_stage = on_stage

    def invoke(self, role: str, version: str, context: dict, parse: Callable[[str], T],
               *, memory_trace: dict | None = None) -> T:
        if self.on_stage is not None:
            self.on_stage(role)
        prompt = _read(version)
        provider = self.node_provider if role == "node" and self.node_provider is not None else self.provider
        for attempt in range(2):
            start = monotonic()
            request = context if attempt == 0 else {
                **context, "format_feedback": "上次未通过输出契约。严格按系统要求返回所有必需字段及正确类型。",
            }
            user, breakdown = prepare_input(prompt, request)
            if request.get("learning_preferences"):
                breakdown["learning_preferences_applied"] = True
            if memory_trace:
                breakdown["memory"] = memory_trace
            status = "unavailable"
            completion = None
            try:
                completion = provider.complete(prompt, user)
                status = "invalid"
                result = parse(completion.text)
                status = "ok"
                return result
            except ValueError:
                if attempt:
                    raise
            finally:
                self.invocations.append(Invocation(
                    role, version, provider.model, attempt, int((monotonic() - start) * 1000),
                    completion.tokens_in if completion else 0, completion.tokens_out if completion else 0, status,
                    completion.cached_tokens if completion else None, breakdown,
                ))
        raise LlmUnavailable("输出契约修复未完成")
