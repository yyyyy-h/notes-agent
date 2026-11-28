"""Shared execution, repair and request tracing for the conversational agents."""

from dataclasses import dataclass
import json
from time import monotonic
from typing import Callable, TypeVar
from uuid import UUID, uuid4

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


class Harness:
    def __init__(self, provider: LlmProvider, request_id: UUID | None = None):
        self.provider = provider
        self.request_id = request_id or uuid4()
        self.invocations: list[Invocation] = []
        self.outcome = "failed"

    def invoke(self, role: str, version: str, context: dict, parse: Callable[[str], T]) -> T:
        prompt = _read(version)
        for attempt in range(2):
            request = context if attempt == 0 else {
                **context, "format_feedback": "上次未通过输出契约。严格按系统要求返回所有必需字段及正确类型。",
            }
            start = monotonic()
            status = "unavailable"
            completion = None
            try:
                completion = self.provider.complete(prompt, json.dumps(request, ensure_ascii=False))
                status = "invalid"
                result = parse(completion.text)
                status = "ok"
                return result
            except ValueError:
                if attempt:
                    raise
            finally:
                self.invocations.append(Invocation(
                    role, version, self.provider.model, attempt, int((monotonic() - start) * 1000),
                    completion.tokens_in if completion else 0, completion.tokens_out if completion else 0, status,
                ))
        raise LlmUnavailable("输出契约修复未完成")
