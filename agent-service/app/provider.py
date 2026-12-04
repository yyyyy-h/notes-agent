"""模型供应商适配。

约定：这一层只负责"发两段文本、收回一段文本"，不做任何业务判断。
"""

from __future__ import annotations

import os
from dataclasses import dataclass
from typing import Protocol

import httpx


@dataclass(frozen=True)
class Completion:
    text: str
    tokens_in: int = 0
    tokens_out: int = 0
    cached_tokens: int | None = None


class LlmProvider(Protocol):
    model: str

    def complete(self, system: str, user: str) -> Completion: ...


class LlmUnavailable(RuntimeError):
    """网络/鉴权/限流等不可用情况。上层据此返回 unavailable。"""


class DeepSeekProvider:
    """DeepSeek（OpenAI 兼容接口）。不引厂商 SDK。"""

    def __init__(
        self,
        api_key: str,
        model: str = "deepseek-flash",
        base_url: str = "https://api.deepseek.com",
        timeout: float = 60.0,
        *,
        thinking: bool | None = None,
        temperature: float | None = None,
        reasoning_effort: str | None = None,
    ) -> None:
        self.api_key = api_key
        self.model = model
        self.base_url = base_url.rstrip("/")
        self.timeout = timeout
        self.thinking = thinking
        self.temperature = temperature
        self.reasoning_effort = reasoning_effort

    @classmethod
    def from_env(cls) -> "DeepSeekProvider":
        key = os.environ.get("LLM_API_KEY", "").strip()
        if not key:
            raise LlmUnavailable("LLM_API_KEY 未配置")
        return cls(
            api_key=key,
            model=os.environ.get("LLM_MODEL", "deepseek-flash"),
            base_url=os.environ.get("LLM_BASE_URL", "https://api.deepseek.com"),
            timeout=float(os.environ.get("LLM_TIMEOUT_SECONDS", "60")),
        )

    def complete(self, system: str, user: str) -> Completion:
        payload = {
            "model": self.model,
            "messages": [
                {"role": "system", "content": system},
                {"role": "user", "content": user},
            ],
            "stream": False,
        }
        if self.thinking is None:
            payload["temperature"] = 0
        else:
            payload["thinking"] = {"type": "enabled" if self.thinking else "disabled"}
            if self.thinking and self.reasoning_effort is not None:
                payload["reasoning_effort"] = self.reasoning_effort
            if not self.thinking and self.temperature is not None:
                payload["temperature"] = self.temperature
        try:
            response = httpx.post(
                f"{self.base_url}/chat/completions",
                headers={
                    "Authorization": f"Bearer {self.api_key}",
                    "Content-Type": "application/json",
                },
                json=payload,
                timeout=self.timeout,
            )
            response.raise_for_status()
            body = response.json()
        except Exception as exc:  # noqa: BLE001 - 任何异常都视为不可用
            raise LlmUnavailable(f"LLM 调用失败: {exc}") from exc

        text = body.get("choices", [{}])[0].get("message", {}).get("content", "")
        if not text.strip():
            raise LlmUnavailable("模型返回为空")
        usage = body.get("usage", {})
        return Completion(
            text=text,
            tokens_in=int(usage.get("prompt_tokens", 0)),
            tokens_out=int(usage.get("completion_tokens", 0)),
            cached_tokens=usage.get("prompt_cache_hit_tokens", (usage.get("prompt_tokens_details") or {}).get("cached_tokens")),
        )
