import json
from threading import BoundedSemaphore
from uuid import uuid4

import httpx
import pytest
from fastapi.testclient import TestClient

from app import tool_harness
from app.contract import AgentRequest
from app.dialogue import DialogueRequest, Discussion, StudyNodeFacts, respond
from app.main import app, get_provider
from app.provider import Completion, LlmUnavailable


class Model:
    model = "test"

    def __init__(self, *outputs):
        self.outputs = iter(outputs)
        self.inputs = []

    def complete(self, system, user):
        self.inputs.append(user)
        return Completion(json.dumps(next(self.outputs), ensure_ascii=False), tokens_in=42, tokens_out=6)


def request(role, **facts):
    return AgentRequest(request_id=uuid4(), role=role, facts={"term": {"name": "线程"}, **facts})


@pytest.mark.parametrize("available", [True, False])
@pytest.mark.parametrize("formal", [True, False])
def test_dialogue_node_searches_notes_before_answering(monkeypatch, available, formal):
    note_id = str(uuid4())

    def post(url, **kwargs):
        assert url.endswith("/notes")
        assert kwargs["json"] == {"text": "进程资源"}
        assert kwargs["headers"]["X-Study-Data-Capability"] == "opaque"
        if not available:
            raise httpx.ReadTimeout("simulation")
        return httpx.Response(200, request=httpx.Request("POST", url), json={
            "materials": [{"source": "并发笔记", "text": "任务共用资源", "noteId": note_id}],
        })

    monkeypatch.setattr(tool_harness.httpx, "post", post)
    tools = tool_harness.StudyToolHarness("dialogue_node", "opaque", "http://test")
    model = Model({"searchNotes": "进程资源"},
                  {"answer": "这就是本轮答案。", "local": {}})
    req = DialogueRequest(text="先找一下我写过的相关记录再回答",
                          studyNode=StudyNodeFacts(name="进程", phase="explained") if formal else None,
                          previous=Discussion(originalQuestion="怎么理解进程", situation="", tension="", outcome=""))
    result = respond(req, model, note_search=lambda text: tools.lookup("search_notes", text))
    assert result.action == "reply"
    assert json.loads(model.inputs[0])["can_search_notes"]
    second = json.loads(model.inputs[1])
    assert not second["can_search_notes"]
    assert second["note_search"]["status"] == ("ok" if available else "timeout")
    assert result.toolTrace["used"] is available
    assert result.materialReferences == ([{"noteId": note_id, "title": "并发笔记"}] if available else [])


def test_formal_node_answers_in_one_call_or_proposes_a_grounded_workflow_action():
    req = DialogueRequest(text="为什么两个线程看见的结果不同？",
                          studyNode=StudyNodeFacts(name="线程", phase="explained", canDraftCurrent=True))
    model = Model({"answer": "先区分两个线程各自何时读取。", "local": {}})
    result = respond(req, model)
    assert result.action == "reply"
    assert len(model.inputs) == 1
    assert json.loads(model.inputs[0])["study_node"]["phase"] == "explained"

    req = req.model_copy(update={"text": "可以，记入笔记吧"})
    model = Model({"studyAction": "note_current", "evidence": "记入笔记"})
    result = respond(req, model)
    assert (result.action, result.studyAction) == ("workflow", "note_current")
    assert len(model.inputs) == 1

    model = Model({"studyAction": "confirm", "evidence": "可以"},
                  {"answer": "我们可以继续了解这个节点。", "local": {}})
    assert respond(req, model).action == "reply"
    assert len(model.inputs) == 2


def test_formal_node_uses_prerequisite_evidence_without_advancing_workflow():
    req = DialogueRequest(text="我卡在进程到底是什么",
                          studyNode=StudyNodeFacts(name="线程", phase="explained"))
    model = Model({"lookupPrerequisite": "进程", "evidence": "卡在进程"},
                  {"answer": "先用进程解释资源归属，再回到线程。", "local": {}})
    evidence = tool_harness.PrerequisiteData(
        evidence={"query": "进程", "name": "进程", "definition": "拥有资源", "status": "confirmed",
                  "relations": ["进程 → 线程"]}, materials=[],
    )
    def lookup(text):
        assert text == "进程"
        return evidence, {"tool": "lookup_prerequisite", "status": "ok"}
    result = respond(req, model, prerequisite_search=lookup)
    assert result.action == "reply" and result.expandedPrerequisite == "进程"
    assert json.loads(model.inputs[1])["note_search"]["prerequisite"]["relations"] == ["进程 → 线程"]


def test_node_preserves_markdown_fences_in_a_model_reply():
    class MarkdownModel:
        model = "test"

        def complete(self, system, user):
            return Completion('```json\n{"answer":"```flow\n进程\n线程\n```","local":{}}\n```')

    req = DialogueRequest(text="画一下", studyNode=StudyNodeFacts(name="线程", phase="explained"))
    assert respond(req, MarkdownModel()).answer == "```flow\n进程\n线程\n```"


def test_node_harness_runs_one_grounded_lookup_and_returns_to_the_question(monkeypatch):
    monkeypatch.setenv("STUDY_DATA_BASE_URL", "http://test")
    def post(url, **kwargs):
        assert url.endswith("/prerequisite")
        assert kwargs["headers"]["X-Study-Data-Capability"] == "opaque"
        return httpx.Response(200, request=httpx.Request("POST", url), json={
            "evidence": {"query": "进程", "name": "进程", "definition": "进程的资料",
                         "status": "confirmed", "relations": []},
            "materials": [],
        })
    monkeypatch.setattr(tool_harness.httpx, "post", post)
    model = Model({"answer": "首答", "new_terms": [], "lookup_prerequisite": "进程",
                   "learning_diagnosis": {"kind": "prerequisite_gap", "evidence": "不明白进程", "stuck_at": "前置"}},
                  {"answer": "看过前置后回到原问题。", "new_terms": []})
    response = tool_harness.run(request("ask", question="我不明白进程"), model, "opaque")
    assert response.expanded_prerequisite == "进程"
    assert response.tool_trace["used"]
    assert [(call.role, call.tokens_in, call.tokens_out) for call in response.model_calls] == [
        ("node", 42, 6), ("node", 42, 6),
    ]
    assert "进程的资料" in model.inputs[1]


def test_planning_uses_dependency_progress_and_retains_valid_first_plan_on_timeout(monkeypatch):
    monkeypatch.setenv("STUDY_DATA_BASE_URL", "http://test")
    plan = {"goal": "线程", "nodes": [{"name": "线程", "status": "unknown", "why": "目标",
                                    "focus": "共享内存", "nextUse": "理解可见性"}], "edges": [], "order": ["线程"]}
    def post(url, **kwargs):
        assert url.endswith("/planning-dependencies")
        return httpx.Response(200, request=httpx.Request("POST", url), json={
            "goal": "线程", "terms": [{"name": "进程", "status": "confirmed"}],
            "dependencies": [{"from": "进程", "to": "线程", "type": "prerequisite"}],
        })
    monkeypatch.setattr(tool_harness.httpx, "post", post)
    model = Model(plan, plan)
    result = tool_harness.run(request("plan"), model, "opaque")
    assert result.status == "ok" and result.tool_trace["used"] and result.baseline_plan
    assert '"status": "confirmed"' in model.inputs[1]
    assert tool_harness.StudyToolHarness("plan", "opaque", "http://test").lookup(
        "lookup_prerequisite", "进程")[1]["status"] == "denied"

    def timeout(*args, **kwargs):
        raise httpx.ReadTimeout("simulation")
    monkeypatch.setattr(tool_harness.httpx, "post", timeout)
    model = Model(plan)
    result = tool_harness.run(request("plan"), model, "opaque")
    assert result.status == "ok" and result.tool_trace["status"] == "timeout" and not result.tool_trace["used"]
    assert len(model.inputs) == 1


def test_registry_denies_unknown_and_cross_role_tools_without_spending_the_budget(monkeypatch):
    def post(url, **kwargs):
        assert kwargs["json"] == {"text": "进程"}
        return httpx.Response(200, request=httpx.Request("POST", url), json={
            "evidence": {"query": "进程", "name": "进程", "definition": "前置资料",
                         "status": "confirmed", "relations": []},
            "materials": [],
        })

    monkeypatch.setattr(tool_harness.httpx, "post", post)
    harness = tool_harness.StudyToolHarness("ask", "opaque", "http://test")
    for tool in ("missing", "lookup_planning_dependencies"):
        assert harness.lookup(tool, "进程")[1]["status"] == "denied"
    trace = harness.lookup("lookup_prerequisite", " 进程 ")[1]
    assert (trace["status"], trace["version"], trace["resultCount"]) == ("ok", 1, 1)
    assert harness.lookup("lookup_prerequisite", "进程")[1]["status"] == "budget_exhausted"


@pytest.mark.parametrize("invalid", [7, "   ", "字" * 101])
def test_invalid_tool_input_never_reaches_transport(monkeypatch, invalid):
    def unexpected(*args, **kwargs):
        pytest.fail("Invalid input reached the transport")

    monkeypatch.setattr(tool_harness.httpx, "post", unexpected)
    harness = tool_harness.StudyToolHarness("ask", "opaque", "http://test")
    assert harness.lookup("lookup_prerequisite", invalid)[1]["status"] == "invalid"
    assert harness.lookup("lookup_prerequisite", "进程")[1]["status"] == "budget_exhausted"


def test_malformed_tool_result_is_discarded_and_releases_capacity(monkeypatch):
    monkeypatch.setattr(tool_harness, "_slots", BoundedSemaphore(1))
    monkeypatch.setenv("STUDY_TOOL_TIMEOUT_MS", "nan")

    def post(url, **kwargs):
        assert kwargs["timeout"] == 4.0
        return httpx.Response(200, request=httpx.Request("POST", url), json={"unexpected": True})

    monkeypatch.setattr(tool_harness.httpx, "post", post)
    for _ in range(2):
        harness = tool_harness.StudyToolHarness("ask", "opaque", "http://test")
        data, trace = harness.lookup("lookup_prerequisite", "进程")
        assert data is None and trace["status"] == "error"


def test_saturated_executor_skips_transport(monkeypatch):
    def unexpected(*args, **kwargs):
        pytest.fail("Saturated tool executor reached the transport")

    slots = BoundedSemaphore(1)
    monkeypatch.setattr(tool_harness, "_slots", slots)
    monkeypatch.setattr(tool_harness.httpx, "post", unexpected)
    with slots:
        harness = tool_harness.StudyToolHarness("ask", "opaque", "http://test")
        assert harness.lookup("lookup_prerequisite", "进程")[1]["status"] == "busy"


def test_duplicate_tool_names_fail_at_registration():
    tool = tool_harness.REGISTRY.resolve("lookup_prerequisite", "ask")
    assert tool is not None
    with pytest.raises(ValueError, match="Duplicate tool name"):
        tool_harness.ToolRegistry(tool, tool)


def test_note_tool_requires_authenticated_gateway_and_reports_execution(monkeypatch):
    monkeypatch.setenv("TEACHING_SCENE_TOKEN", "test-note-gateway")
    output = {"title": "线程笔记", "body": "线程在一个进程内执行，共享该进程的地址空间与资源。",
              "concepts": [], "relations": []}
    model = Model(output)
    monkeypatch.setitem(app.dependency_overrides, get_provider, lambda: model)
    req = request("note", explanation="线程共享同一个进程的地址空间。").model_dump(mode="json")
    headers = {"Authorization": "Bearer test-note-gateway", "X-Owner-Id": str(uuid4())}
    with TestClient(app) as client:
        assert client.post("/v1/note", json=req).status_code == 401
        assert client.post("/v1/note", json={**req, "role": "ask"}, headers=headers).status_code == 422
        assert not model.inputs
        response = client.post("/v1/note", json=req, headers=headers)
    assert response.status_code == 200
    result = response.json()
    assert result["status"] == "ok" and result["request_id"] == req["request_id"]
    assert result["payload"]["title"] == output["title"]
    assert result["model_calls"][0]["tokens_in"] == 42
    trace = result["tool_trace"]
    assert (trace["tool"], trace["version"], trace["status"], trace["used"]) == (
        "prepare_note_draft", 1, "ok", True,
    )
    assert len(model.inputs) == 1


def test_note_tool_reports_provider_failure_without_draft():
    from app.note_tool import NoteRequest, run

    class UnavailableModel:
        def complete(self, system, user):
            raise LlmUnavailable("simulation")

    req = NoteRequest.model_validate(request("note", explanation="讲解原文").model_dump())
    result = run(req, UnavailableModel())
    assert result.status == "unavailable" and result.payload is None
    assert result.tool_trace["status"] == "error" and not result.tool_trace["used"]
