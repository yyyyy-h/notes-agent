"""Validated execution and accounting for registered tools."""

from collections.abc import Callable
from dataclasses import dataclass
from threading import BoundedSemaphore, Lock
from time import monotonic
from typing import Generic, TypeVar
from uuid import uuid4

import httpx
from pydantic import BaseModel, ValidationError

Context = TypeVar("Context")


@dataclass(frozen=True)
class Tool(Generic[Context]):
    name: str
    version: int
    roles: frozenset[str]
    reason: str
    input_model: type[BaseModel]
    output_model: type[BaseModel]
    handler: Callable[[Context, BaseModel, float | None], object]
    result_count: Callable[[BaseModel], int | None]


class ToolRegistry(Generic[Context]):
    def __init__(self, *tools: Tool[Context]):
        self._tools = {tool.name: tool for tool in tools}
        if len(self._tools) != len(tools):
            raise ValueError("Duplicate tool name")

    def resolve(self, name: str, role: str) -> Tool[Context] | None:
        tool = self._tools.get(name)
        return tool if tool and role in tool.roles else None


class ToolExecutor(Generic[Context]):
    def __init__(self, registry: ToolRegistry[Context], role: str, context: Context,
                 *, max_calls: int, slots: BoundedSemaphore, timeout: float | None = None):
        self._registry = registry
        self._role = role
        self._context = context
        self._remaining = max_calls
        self._timeout = timeout
        self._slots = slots
        self._budget_lock = Lock()

    def execute(self, name: str, arguments: object):
        started = monotonic()
        trace = {"callId": str(uuid4()), "tool": name, "used": False, "resultCount": 0}

        def finish(status, data=None):
            return data, {**trace, "status": status, "elapsedMs": int((monotonic() - started) * 1000)}

        tool = self._registry.resolve(name, self._role)
        if tool is None:
            return finish("denied")
        trace.update(version=tool.version, reason=tool.reason)
        with self._budget_lock:
            if self._remaining == 0:
                return finish("budget_exhausted")
            self._remaining -= 1
        try:
            validated = tool.input_model.model_validate(arguments)
        except ValidationError:
            return finish("invalid")
        if not self._slots.acquire(blocking=False):
            return finish("busy")
        try:
            raw = tool.handler(self._context, validated, self._timeout)
            data = tool.output_model.model_validate(raw)
            count = tool.result_count(data)
            if count is None:
                return finish("error", data)
            trace["resultCount"] = count
            return finish("ok", data) if count else finish("empty")
        except httpx.TimeoutException:
            return finish("timeout")
        except (httpx.HTTPError, ValueError):
            return finish("error")
        finally:
            self._slots.release()
