"""契约测试：与 Java 侧使用**同一份** schema 与 fixtures。

任何一端改了契约而另一端没跟上，这里就会红——这是双语言协作的保险丝。
"""

from __future__ import annotations

import json
from pathlib import Path

import pytest
from jsonschema import Draft202012Validator

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts"
FIXTURES = CONTRACTS / "fixtures"


def _schema() -> dict:
    return json.loads((CONTRACTS / "agent-v1.schema.json").read_text(encoding="utf-8"))


def _fixture(name: str) -> dict:
    return json.loads((FIXTURES / name).read_text(encoding="utf-8"))


@pytest.mark.parametrize(
    "name",
    ["teach.request.json", "judge.request.json", "teach.response.ok.json", "judge.response.ok.json"],
)
def test_fixtures_match_shared_schema(name: str) -> None:
    validator = Draft202012Validator(_schema())
    errors = list(validator.iter_errors(_fixture(name)))
    assert errors == [], [f"{'/'.join(map(str, e.path))}: {e.message}" for e in errors]


def test_payload_subschemas_are_reachable() -> None:
    """payload 的 two-arm oneOf 必须能分别校验提案与判定。"""
    schema = _schema()
    assert "proposal" in schema["$defs"]
    assert "judgement" in schema["$defs"]

    proposal_errors = list(
        Draft202012Validator({"$defs": schema["$defs"], **schema["$defs"]["proposal"]}).iter_errors(
            _fixture("teach.response.ok.json")["payload"]
        )
    )
    assert proposal_errors == []

    judgement_errors = list(
        Draft202012Validator({"$defs": schema["$defs"], **schema["$defs"]["judgement"]}).iter_errors(
            _fixture("judge.response.ok.json")["payload"]
        )
    )
    assert judgement_errors == []


def test_proposal_rejects_extra_fields() -> None:
    """模型夹带新字段必须被拒（additionalProperties: false）。"""
    schema = _schema()
    bad = {"explanation": "x" * 40, "new_terms": [], "chapters": ["越权内容"]}
    errors = list(
        Draft202012Validator({"$defs": schema["$defs"], **schema["$defs"]["proposal"]}).iter_errors(bad)
    )
    assert errors, "多余字段应当被拒绝"


def test_proposal_rejects_too_many_new_terms() -> None:
    schema = _schema()
    bad = {"explanation": "x" * 40, "new_terms": [{"name": "a"}, {"name": "b"}, {"name": "c"}]}
    errors = list(
        Draft202012Validator({"$defs": schema["$defs"], **schema["$defs"]["proposal"]}).iter_errors(bad)
    )
    assert errors, "新术语超过 2 个应当被拒绝"
