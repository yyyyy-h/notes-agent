"""服务逻辑测试：用可编排的假模型，不花钱、不联网。"""

from __future__ import annotations

import json
import uuid
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from app import service
from app.contract import AgentRequest
from app.main import app, get_provider
from app.provider import Completion, LlmUnavailable

FIXTURES = Path(__file__).resolve().parents[2] / "contracts" / "fixtures"


class FakeProvider:
    model = "fake-model"

    def __init__(self, replies: list[str]) -> None:
        self.replies = list(replies)
        self.calls = 0

    def complete(self, system: str, user: str) -> Completion:
        self.calls += 1
        if not self.replies:
            raise LlmUnavailable("假模型：没有更多回复")
        return Completion(text=self.replies.pop(0), tokens_in=10, tokens_out=5)


def _request(name: str = "teach.request.json") -> AgentRequest:
    return AgentRequest.model_validate(json.loads((FIXTURES / name).read_text(encoding="utf-8")))


GOOD_PROPOSAL = json.dumps(
    {
        "explanation": "幂等就是同一请求重复执行对状态影响相同，用来兜住重试带来的重复请求。",
        "new_terms": [],
    },
    ensure_ascii=False,
)

GOOD_JUDGEMENT = json.dumps(
    {
        "passed": False,
        "mandatory_missing": ["M2"],
        "bonus_missing": ["B1"],
        "feedback": "没说清什么时候不成立。",
    },
    ensure_ascii=False,
)


def test_proposal_ok() -> None:
    resp = service.run(_request(), FakeProvider([GOOD_PROPOSAL]))
    assert resp.status == "ok"
    assert resp.payload is not None
    assert resp.trace is not None
    assert resp.trace.repair_attempts == 0
    assert resp.trace.prompt_version.startswith("proposer-system")


def test_repair_loop_recovers() -> None:
    """第一次输出不是 JSON → 修复循环 → 第二次合法。"""
    provider = FakeProvider(["我觉得讲得挺好的", GOOD_PROPOSAL])
    resp = service.run(_request(), provider)
    assert resp.status == "ok"
    assert provider.calls == 2
    assert resp.trace is not None
    assert resp.trace.repair_attempts == 1


def test_reject_after_retries() -> None:
    provider = FakeProvider(["乱码"] * 3)
    resp = service.run(_request(), provider)
    assert resp.status == "rejected"
    assert resp.error is not None
    assert resp.error.code == "OUTPUT_INVALID"


def test_rejects_extra_fields_from_model() -> None:
    """模型夹带字段 → 契约拒绝 → 修复后仍带 → 最终 rejected。"""
    leaky = json.dumps(
        {"explanation": "x" * 40, "new_terms": [], "chapters": ["越权"]}, ensure_ascii=False
    )
    resp = service.run(_request(), FakeProvider([leaky] * 3))
    assert resp.status == "rejected"


def test_unavailable_when_model_down() -> None:
    class Down:
        model = "down"

        def complete(self, system: str, user: str) -> Completion:
            raise LlmUnavailable("连不上")

    resp = service.run(_request(), Down())
    assert resp.status == "unavailable"
    assert resp.error is not None
    assert resp.error.code == "LLM_UNAVAILABLE"


def test_judge_ok() -> None:
    resp = service.run(_request("judge.request.json"), FakeProvider([GOOD_JUDGEMENT]))
    assert resp.status == "ok"
    assert resp.payload is not None
    assert resp.payload.passed is False
    assert resp.payload.mandatory_missing == ["M2"]


def test_judge_prompt_contains_restatement_in_untrusted_zone() -> None:
    req = _request("judge.request.json")
    system, user = service.build_user_prompt(req)
    assert "【Z3 待判定的复述" in user
    assert req.facts.restatement in user
    assert "不得降低" in system


def test_proposer_prompt_carries_memory_facts() -> None:
    """记忆必须真的进提示词，否则"有记忆"只是口号。"""
    req = _request("teach.request.json")
    _, user = service.build_user_prompt(req)
    assert "重试" in user            # 已掌握锚点
    assert "M2×2" in user            # 反复缺的维度
    assert "note-42" in user         # 检索到的材料
    assert "禁止使用的术语：执行流" in user


def test_http_teach_endpoint() -> None:
    app.dependency_overrides[get_provider] = lambda: FakeProvider([GOOD_PROPOSAL])
    try:
        client = TestClient(app)
        resp = client.post("/v1/teach", json=_request().model_dump(mode="json"))
        assert resp.status_code == 200
        body = resp.json()
        assert body["status"] == "ok"
        assert body["payload"]["explanation"].startswith("幂等")
    finally:
        app.dependency_overrides.clear()


def test_health_endpoint() -> None:
    client = TestClient(app)
    body = client.get("/v1/health").json()
    assert body["status"] == "UP"
    assert body["prompts"]["proposer"] == "proposer-system-v1"


@pytest.mark.parametrize("role", ["proposer", "judge"])
def test_request_id_is_echoed(role: str) -> None:
    req_id = str(uuid.uuid4())
    req = _request().model_copy(update={"request_id": uuid.UUID(req_id)})
    reply = GOOD_PROPOSAL if role == "proposer" else GOOD_JUDGEMENT
    resp = service.run(req.model_copy(update={"role": role}), FakeProvider([reply]))
    assert str(resp.request_id) == req_id
