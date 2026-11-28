from dataclasses import asdict
from uuid import uuid4

from fastapi.testclient import TestClient

from app.main import app
from app.provider import Completion, DeepSeekProvider
from app.teaching_api import require_store


def test_gateway_saves_and_reads_only_the_requested_owner_and_session(monkeypatch):
    class Store:
        def __init__(self):
            self.rows = {}

        def save(self, owner, conversation, session, term, explanation, task):
            self.rows[owner, conversation, session, term] = (explanation, task)

        def read(self, owner, conversation, session, term):
            return self.rows.get((owner, conversation, session, term))

    monkeypatch.setenv("TEACHING_SCENE_TOKEN", "test-gateway-token")
    store = Store()
    app.dependency_overrides[require_store] = lambda: store
    owner, other, conversation, session, term = (uuid4() for _ in range(5))
    url = f"/internal/teaching/scenes/{conversation}/{session}/{term}"
    headers = {"Authorization": "Bearer test-gateway-token", "X-Owner-Id": str(owner)}
    try:
        with TestClient(app) as client:
            assert client.put(url, json={"explanation": "讲解快照"}).status_code == 401
            scene = {"explanation": "讲解快照", "task": {
                "goal": "计数器", "why": "理解并发更新", "focus": "失败后重读", "nextUse": "重试循环"}}
            assert client.put(url, headers=headers, json=scene).status_code == 204
            assert client.get(url, headers=headers).json() == scene
            assert client.get(url, headers={**headers, "X-Owner-Id": str(other)}).status_code == 404
            other_session = f"/internal/teaching/scenes/{conversation}/{uuid4()}/{term}"
            assert client.get(other_session, headers=headers).status_code == 404
    finally:
        app.dependency_overrides.pop(require_store, None)


def test_gateway_keeps_adopted_plan_versions_immutable(monkeypatch):
    class Store:
        def __init__(self):
            self.rows = {}

        def save_plan(self, owner, conversation, session, version, plan):
            return self.rows.setdefault((owner, conversation, session, version), plan) == plan

        def read_plan(self, owner, conversation, session, version):
            return self.rows.get((owner, conversation, session, version))

    monkeypatch.setenv("TEACHING_SCENE_TOKEN", "test-gateway-token")
    store = Store()
    monkeypatch.setitem(app.dependency_overrides, require_store, lambda: store)
    owner, other, conversation, session, first, second = (uuid4() for _ in range(6))
    base = f"/internal/teaching/plans/{conversation}/{session}"
    headers = {"Authorization": "Bearer test-gateway-token", "X-Owner-Id": str(owner)}
    plan = {"plan": {"goal": "计数器", "nodes": [{"name": "CAS", "focus": "原子更新"}]}}
    other_plan = {"plan": {"goal": "无锁队列", "nodes": [{"name": "CAS", "focus": "交换指针"}]}}
    with TestClient(app) as client:
        assert client.put(f"{base}/{first}", json=plan).status_code == 401
        assert client.get(f"{base}/{first}", headers=headers).status_code == 404
        assert client.put(f"{base}/{first}", headers=headers, json=plan).status_code == 204
        assert client.put(f"{base}/{first}", headers=headers, json=plan).status_code == 204
        assert client.put(f"{base}/{first}", headers=headers, json=other_plan).status_code == 409
        assert client.put(f"{base}/{second}", headers=headers, json=other_plan).status_code == 204
        assert client.get(f"{base}/{first}", headers=headers).json() == plan
        assert client.get(f"{base}/{second}", headers=headers).json() == other_plan
        assert client.get(f"{base}/{first}", headers={**headers, "X-Owner-Id": str(other)}).status_code == 404
        assert client.get(f"/internal/teaching/plans/{uuid4()}/{session}/{first}", headers=headers).status_code == 404


def test_dialogue_traces_are_tenant_scoped_and_exclude_prompt_text(monkeypatch):
    class Model:
        model = "test-model"

        def complete(self, system, prompt):
            if "上层规划 Agent" in system:
                return Completion('{"action":"answer","scope":"new","situation":"","tension":"","outcome":"",'
                                  '"intent":"","confusion":"","steps":[],"focus":"给出判断","evidence":"私人问题"}', 3, 5)
            return Completion('{"answer":"回答","local":{"confusion":"","explanationTried":""},"change":null}', 8, 13)

    class Store:
        rows = {}

        def save_dialogue_trace(self, owner, conversation, harness):
            self.rows[owner, harness.request_id] = {
                "requestId": harness.request_id, "outcome": harness.outcome,
                "invocations": [asdict(item) for item in harness.invocations],
            }

        def read_dialogue_trace(self, owner, request):
            return self.rows.get((owner, request))

    monkeypatch.setenv("TEACHING_SCENE_TOKEN", "test-gateway-token")
    monkeypatch.setattr(DeepSeekProvider, "from_env", lambda: Model())
    monkeypatch.setitem(app.dependency_overrides, require_store, Store)
    owner, other, request = (uuid4() for _ in range(3))
    url = "/internal/teaching/dialogue"
    headers = {"Authorization": "Bearer test-gateway-token", "X-Owner-Id": str(owner)}
    with TestClient(app) as client:
        assert client.post(url, json={"text": "私人问题"}).status_code == 401
        assert client.post(url, headers=headers, json={"text": "私人问题", "requestId": str(request)}).status_code == 200
        trace = client.get(f"{url}/traces/{request}", headers=headers)
        assert trace.status_code == 200
        assert [item["role"] for item in trace.json()["invocations"]] == ["planner", "node"]
        assert "私人问题" not in trace.text
        assert client.get(f"{url}/traces/{request}", headers={**headers, "X-Owner-Id": str(other)}).status_code == 404
