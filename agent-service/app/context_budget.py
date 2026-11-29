"""Budget natural-dialogue input using the DeepSeek V4 tokenizer when installed."""

import json
import os
from functools import lru_cache
from pathlib import Path

INPUT_BUDGET = 320_000


@lru_cache(maxsize=1)
def _tokenizer():
    path = Path(os.environ.get("DEEPSEEK_TOKENIZER_PATH", "tokenizer.json"))
    if not path.is_file():
        return None
    from tokenizers import Tokenizer
    return Tokenizer.from_file(str(path))


def _count(text: str) -> int:
    tokenizer = _tokenizer()
    return len(tokenizer.encode(text, add_special_tokens=False).ids) if tokenizer else len(text.encode("utf-8"))


def _json(value) -> str:
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"))


def turn_tokens(turn: dict) -> int:
    return _count(_json(turn)) + 1


def prepare_input(system: str, context: dict) -> tuple[str, dict]:
    if "recent" not in context:
        user = _json(context)
        return user, _breakdown(system, user, 0)

    fixed = {**context, "recent": []}
    available = INPUT_BUDGET - _count(system) - _count(_json(fixed)) - 64
    newest = []
    history = context["recent"]
    for turn in reversed(history):
        cost = turn_tokens(turn)
        if cost > available:
            break
        available -= cost
        newest.append(turn)

    kept = newest[::-1]
    user = _json({**fixed, "recent": kept})
    while kept and _count(system) + _count(user) + 64 > INPUT_BUDGET:
        kept.pop(0)
        user = _json({**fixed, "recent": kept})
    usage = _breakdown(system, user, max(0, _count(user) - _count(_json(fixed))))
    usage["history_truncated"] = len(kept) < len(history)
    return user, usage


def _breakdown(system: str, user: str, history_tokens: int) -> dict:
    return {
        "budget": INPUT_BUDGET,
        "history_tokens": history_tokens,
        "system_tokens": _count(system),
        "context_tokens": max(0, _count(user) - history_tokens),
        "counting": "deepseek-v4" if _tokenizer() else "utf8-upper-bound",
    }
