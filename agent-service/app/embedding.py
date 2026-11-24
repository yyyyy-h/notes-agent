"""嵌入服务（SiliconFlow / OpenAI 兼容）。

职责：把文本变成向量。**不做任何检索或判断**——检索在 Java 的 SQL 里做。
"""

from __future__ import annotations

import os
from dataclasses import dataclass

import httpx


@dataclass(frozen=True)
class EmbeddingResult:
    vectors: list[list[float]]
    model: str
    dim: int


class EmbeddingUnavailable(RuntimeError):
    """网络/鉴权/限流等不可用。"""


class SiliconFlowEmbedding:
    """SiliconFlow 的 /v1/embeddings（OpenAI 兼容）。

    <p>注意：密钥用 **EMBEDDING_API_KEY**，与聊天用的 LLM_API_KEY 分开，
    避免换模型时互相牵连。
    """

    def __init__(self, api_key: str, model: str, base_url: str, timeout: float = 30.0,
                 dim: int = 1024) -> None:
        self.api_key = api_key
        self.model = model
        self.base_url = base_url.rstrip("/")
        self.timeout = timeout
        self.dim = dim

    @classmethod
    def from_env(cls) -> "SiliconFlowEmbedding":
        key = os.environ.get("EMBEDDING_API_KEY", "").strip()
        if not key:
            raise EmbeddingUnavailable("EMBEDDING_API_KEY 未配置")
        return cls(
            api_key=key,
            model=os.environ.get("EMBEDDING_MODEL", "BAAI/bge-m3"),
            base_url=os.environ.get("EMBEDDING_BASE_URL", "https://api.siliconflow.cn"),
            timeout=float(os.environ.get("EMBEDDING_TIMEOUT_SECONDS", "30")),
            dim=int(os.environ.get("EMBEDDING_DIM", "1024")),
        )

    def embed(self, texts: list[str]) -> EmbeddingResult:
        if not texts:
            return EmbeddingResult(vectors=[], model=self.model, dim=self.dim)
        try:
            response = httpx.post(
                f"{self.base_url}/v1/embeddings",
                headers={
                    "Authorization": f"Bearer {self.api_key}",
                    "Content-Type": "application/json",
                },
                json={"model": self.model, "input": texts},
                timeout=self.timeout,
            )
            response.raise_for_status()
            body = response.json()
        except Exception as exc:  # noqa: BLE001
            raise EmbeddingUnavailable(f"嵌入调用失败: {exc}") from exc

        data = body.get("data") or []
        vectors = [item["embedding"] for item in data]
        if len(vectors) != len(texts):
            raise EmbeddingUnavailable("嵌入返回条数与输入不一致")
        dim = len(vectors[0]) if vectors else self.dim
        return EmbeddingResult(vectors=vectors, model=self.model, dim=dim)
