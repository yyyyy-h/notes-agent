"""Public web search for the shared dialogue node."""

import os
from threading import BoundedSemaphore

import httpx
from pydantic import BaseModel, ConfigDict, Field

from .provider import DeepSeekProvider
from .tool_registry import Tool, ToolExecutor, ToolRegistry

_BASE_URL = "https://api.deepseek.com"
_RESULT_LIMIT = 10
_EXCERPT_LIMIT = 1400
_slots = BoundedSemaphore(8)


class WebQuery(BaseModel):
    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)
    query: str = Field(min_length=1, max_length=128)
    count: int = Field(default=5, strict=True, ge=1, le=_RESULT_LIMIT)


class WebReference(BaseModel):
    title: str
    url: str


class WebHit(WebReference):
    excerpt: str = Field(max_length=_EXCERPT_LIMIT)


class WebResults(BaseModel):
    results: list[WebHit] = Field(max_length=_RESULT_LIMIT)


def _search(api_key: str, arguments: WebQuery, timeout: float | None) -> WebResults:
    response = httpx.post(
        f"{_BASE_URL}/v1/tools/search",
        headers={"Authorization": f"Bearer {api_key}"},
        json=arguments.model_dump(),
        timeout=timeout,
    )
    response.raise_for_status()
    raw = response.json()
    if not isinstance(raw, dict) or not isinstance(raw.get("results"), list):
        raise ValueError("Invalid DeepSeek search response")
    hits: dict[str, WebHit] = {}
    for row in raw["results"][:arguments.count]:
        if not isinstance(row, dict) or not isinstance(row.get("url"), str):
            continue
        try:
            url = httpx.URL(row["url"])
        except httpx.InvalidURL:
            continue
        if url.scheme not in {"http", "https"} or not url.host or url.userinfo or len(str(url)) > 2048:
            continue
        title = row.get("title")
        excerpt = next((row[field].strip() for field in ("summary", "snippet")
                        if isinstance(row.get(field), str) and row[field].strip()), "")
        if not excerpt:
            continue
        hits.setdefault(str(url), WebHit(
            title=(title.strip() if isinstance(title, str) else "")[:180] or url.host,
            url=str(url), excerpt=excerpt[:_EXCERPT_LIMIT],
        ))
    return WebResults(results=list(hits.values()))


_registry = ToolRegistry(Tool(
    name="web_search", version=2, roles=frozenset({"dialogue_node"}),
    reason="为当前问题检索公开网页",
    input_model=WebQuery, output_model=WebResults, handler=_search,
    result_count=lambda result: len(result.results),
))


def configured_web_search(provider: DeepSeekProvider, *, account_only: bool = False):
    if os.getenv("WEB_SEARCH_ENABLED", "true").strip().lower() != "true":
        return None
    api_key = "" if account_only else os.getenv("WEB_SEARCH_API_KEY", "").strip()
    if not api_key and isinstance(provider, DeepSeekProvider) and provider.base_url in {_BASE_URL, f"{_BASE_URL}/v1"}:
        api_key = provider.api_key
    if not api_key:
        return None
    executor = ToolExecutor(_registry, "dialogue_node", api_key, max_calls=1, slots=_slots, timeout=8.0)
    return lambda lookup: executor.execute("web_search", lookup.model_dump())
