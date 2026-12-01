import json
from uuid import uuid4

from app.contract import RecentTurn
from app.dialogue import DialogueRequest, Discussion, NodeContext, respond
from app.dialogue_memory import MemoryStoreError, prepare_node_memory
from app.harness import Harness
from app.provider import Completion


class Model:
    model = "test"

    def __init__(self, decisions):
        self.outputs = iter(decisions)
        self.inputs = []

    def complete(self, system, text):
        self.inputs.append((system, json.loads(text)))
        return Completion(next(self.outputs))


def decision(**changes):
    return json.dumps({
        "action": "answer", "scope": "continue", "situation": "工作后感到疲惫",
        "tension": "怕硬撑，也怕停了回不来", "outcome": "判断什么时候可以休息",
        "intent": "做出可执行的选择", "confusion": "如何重新开始",
        "steps": ["区分限制", "确定回到任务的第一步"],
        "focus": "用同一个晚间任务比较继续与暂停", "evidence": "停了回不来", **changes,
    })


def reply(change=None):
    return json.dumps({"answer": "先明确明天从哪里接上，再决定今天是否休息。",
                       "local": {"confusion": "复工时先做什么", "explanationTried": "用了列提纲的例子"},
                       "change": change})


def test_old_correction_is_compacted_and_recalled_without_sending_raw_history(monkeypatch):
    import app.dialogue_memory as memory
    monkeypatch.setattr(memory, "turn_tokens", lambda turn: 10_000)
    correction = "我卡的是可见性，已经懂了共享同一个变量。"
    source = str(uuid4())
    recent = [{"id": source, "role": "you", "text": correction}, *[
        {"id": str(uuid4()), "role": "agent", "text": f"后续例子 {i}"} for i in range(6)
    ]]
    request = DialogueRequest(text="可见性那步怎么发生？", recent=recent,
                              conversationId=uuid4(), topicId=uuid4(),
                              previous=Discussion(originalQuestion="线程如何共享变量？",
                                                  situation="", tension="", outcome=""))
    entry = {"kind": "correction", "status": "stated", "message_id": source, "quote": "我卡的是可见性",
             "summary": "用户已经理解共享变量，卡在另一个线程什么时候看到修改。"}

    class Store:
        segments = []

        def read_dialogue_memory(self, *key):
            return self.segments.copy()

        def save_dialogue_memory(self, *args):
            segment = args[-1]
            self.segments.append(segment)
            return segment

    store, owner = Store(), uuid4()

    def run(req, outputs):
        provider = Model(outputs)
        harness = Harness(provider)
        respond(req, provider, harness, lambda: prepare_node_memory(store, owner, req, harness))
        return provider, harness

    provider, harness = run(request, [json.dumps({"entries": [entry]}), reply()])
    node = provider.inputs[-1][1]
    assert entry in node["recalled"]
    assert not any(turn["text"] == correction for turn in node["recent"])
    assert [call.role for call in harness.invocations] == ["compression", "node"]
    assert harness.invocations[-1].context["memory"]["recalled_message_ids"] == [source]

    out_of_window = request.model_copy(update={"recent": request.recent[1:]})
    provider, harness = run(out_of_window, [reply()])
    assert provider.inputs[0][1]["recalled"] == [entry]
    assert [call.role for call in harness.invocations] == ["node"]


def test_memory_store_failure_keeps_available_raw_history():
    class Store:
        def read_dialogue_memory(self, *key):
            raise MemoryStoreError()

    request = DialogueRequest(text="刚才那一步？", conversationId=uuid4(), topicId=uuid4(),
                              recent=[{"id": uuid4(), "role": "you", "text": "原话"}])
    provider = Model([])
    recent, recalled, trace = prepare_node_memory(Store(), uuid4(), request, Harness(provider))
    assert recent[0]["text"] == "原话"
    assert recalled == []
    assert trace["status"] == "degraded"


def test_follow_up_that_changes_the_core_problem_reaches_planner_without_local_history():
    previous = Discussion(originalQuestion="怎么把握放纵和放过的界限？",
                          situation="", tension="", outcome="", focus="判断该不该停")
    provider = Model([reply({"kind": "core_confusion", "evidence": "停了回不来", "impact": "讨论恢复行动"}),
                      decision()])
    harness = Harness(provider)
    result = respond(DialogueRequest(text="我怕停了回不来", previous=previous,
                      recent=[RecentTurn(role="you", text="某一个节点上的小问题")],
                      nodeContext=NodeContext(confusion="只在节点使用的内容")), provider, harness)
    assert result.action == "reply"
    assert result.discussion.originalQuestion == previous.originalQuestion
    assert result.discussion.focus == "用同一个晚间任务比较继续与暂停"
    assert result.resetNode
    assert [item.role for item in harness.invocations] == ["node", "planner"]
    assert provider.inputs[0][1]["local"]["confusion"] == "只在节点使用的内容"
    planner_context = provider.inputs[1][1]
    assert "local" not in planner_context
    assert planner_context["recent"] == []
    assert planner_context["text"] == "停了回不来"


def test_saved_preferences_reach_both_agents_without_dialogue_history():
    provider = Model([decision(evidence="应该休息"), reply()])
    harness = Harness(provider)
    respond(DialogueRequest(text="我应该休息吗", learning_preferences={"structure": "先看知识地图"}),
            provider, harness)
    assert [payload["learning_preferences"] for _, payload in provider.inputs] == [
        {"structure": "先看知识地图"}, {"structure": "先看知识地图"},
    ]
    assert all(call.context["learning_preferences_applied"] for call in harness.invocations)


def test_local_question_stays_with_node_and_keeps_shared_intent_intact():
    previous = Discussion(originalQuestion="何时该休息？", situation="", tension="原来的权衡",
                          outcome="", focus="继续还是暂停")
    provider = Model([reply()])
    harness = Harness(provider)
    result = respond(DialogueRequest(text="第一步具体怎么做？", previous=previous), provider, harness)
    assert result.discussion == previous
    assert result.nodeContext.confusion == "复工时先做什么"
    assert not result.resetNode
    assert [item.role for item in harness.invocations] == ["node"]


def test_intent_versions_keep_route_progress_separate_from_user_corrections():
    opening_source, correction_source = uuid4(), uuid4()
    original_quote = "我想判断什么时候可以休息"
    provider = Model([decision(evidence=original_quote), reply()])
    opened = respond(DialogueRequest(text="沿着刚才的话继续聊",
                                     recent=[{"id": opening_source, "role": "you", "text": original_quote}]),
                     provider).discussion
    assert opened.intentRevision.version == 1
    assert opened.intentRevision.source_message_id == opening_source
    assert provider.inputs[1][1]["discussion"]["intentRevision"]["version"] == 1

    evidence = "我已经试过列提纲了"
    provider = Model([reply({"kind": "progress", "evidence": evidence, "impact": "试下一个例子"}),
                      decision(evidence=evidence, intent="规划器自行改了目标", focus="验证复工时间")])
    progressed = respond(DialogueRequest(text=evidence, previous=opened), provider).discussion
    assert progressed.focus == "验证复工时间"
    assert progressed.intent == opened.intent
    assert progressed.evidence == opened.evidence
    assert progressed.intentRevision == opened.intentRevision

    evidence = "我担心的是打断节奏，而不是怕休息"
    provider = Model([reply({"kind": "tension", "evidence": evidence, "impact": "改用节奏判断"}),
                      decision(evidence=evidence, tension="恢复精力与保护工作节奏", intent="仍不能改目标")])
    revised = respond(DialogueRequest(text=evidence, sourceMessageId=correction_source, previous=progressed),
                      provider).discussion
    assert revised.intent == opened.intent
    assert revised.tension == "恢复精力与保护工作节奏"
    assert revised.evidence == evidence
    assert revised.intentRevision.version == 2
    assert revised.intentRevision.parent_id == opened.intentRevision.id
    assert revised.intentRevision.source_message_id == correction_source


def test_node_cannot_escalate_an_unverifiable_quote():
    previous = Discussion(originalQuestion="何时该休息？", situation="", tension="", outcome="")
    provider = Model([reply({"kind": "intent", "evidence": "完全换了目标", "impact": "重排后续任务"})])
    result = respond(DialogueRequest(text="第一步具体怎么做？", previous=previous), provider)
    assert len(provider.inputs) == 1
    assert result.discussion == previous


def test_question_with_no_study_request_cannot_become_a_curriculum():
    provider = Model([decision(action="study", evidence="放过和放纵"), reply()])
    result = respond(DialogueRequest(text="放过和放纵怎么区分？"), provider)
    assert result.action == "reply"
    assert len(provider.inputs) == 2


def test_repair_uses_one_trace_and_keeps_role_metadata():
    provider = Model(["invalid", decision(evidence="应该休息吗"), reply()])
    harness = Harness(provider)
    result = respond(DialogueRequest(text="我应该休息吗"), provider, harness)
    assert result.action == "reply"
    assert [(item.role, item.attempt, item.status) for item in harness.invocations] == [
        ("planner", 0, "invalid"), ("planner", 1, "ok"), ("node", 0, "ok")]
    assert harness.outcome == "opened"


def test_ungrounded_planner_falls_back_to_node_without_manufacturing_a_shared_dilemma():
    provider = Model([decision(), decision(), reply()])
    harness = Harness(provider)
    result = respond(DialogueRequest(text="怎么分辨合理调整和逃避？"), provider, harness)
    assert result.action == "reply"
    assert result.discussion.tension == ""
    assert harness.outcome == "planner_fallback"
    assert [item.status for item in harness.invocations] == ["invalid", "invalid", "ok"]


def test_node_can_propose_study_without_a_fixed_phrase():
    text = "我每次看到锁和线程池都卡住，想从基础一路补上来"
    evidence = "想从基础一路补上来"
    provider = Model([
        decision(evidence=evidence),
        reply({"kind": "study", "evidence": evidence, "impact": "按顺序补齐 Java 并发前置"}),
        decision(action="study", evidence=evidence, focus="Java 并发基础"),
    ])
    harness = Harness(provider)
    result = respond(DialogueRequest(text=text), provider, harness)
    assert result.action == "study"
    assert result.goal == "Java 并发基础"
    assert result.studyIntent.version == 1
    assert result.studyIntent.requestEvidence == evidence
    assert result.studyIntent.originalQuestion == text
    assert [call.role for call in harness.invocations] == ["planner", "node", "planner"]
    assert provider.inputs[2][1]["text"] == evidence


def test_study_proposal_can_be_declined_by_the_planner():
    previous = Discussion(originalQuestion="线程和进程怎么区分？", situation="", tension="", outcome="")
    text = "教我为什么线程切换有开销"
    provider = Model([
        reply({"kind": "study", "evidence": text, "impact": "拟议线程基础"}),
        decision(evidence=text),
    ])
    result = respond(DialogueRequest(text=text, previous=previous), provider)
    assert result.action == "reply"
    assert result.discussion == previous


def test_discussion_closes_only_after_user_explicitly_says_it_is_resolved():
    previous = Discussion(originalQuestion="怎么判断？", situation="", tension="", outcome="")
    provider = Model([])
    result = respond(DialogueRequest(text="这个问题想清楚了。", previous=previous), provider)
    assert result.discussion.resolved
    assert provider.inputs == []

def test_both_agents_receive_long_history_by_token_budget(monkeypatch):
    from app import context_budget

    monkeypatch.setattr(context_budget, "_count", len)
    recent = [{"role": "you", "text": f"{i:04d} " + "a" * 9_000} for i in range(37)]
    request = DialogueRequest(text="我应该休息吗", recent=recent)
    provider = Model([decision(evidence="应该休息吗"), reply()])
    harness = Harness(provider)
    respond(request, provider, harness)

    for (_, context), invocation in zip(provider.inputs, harness.invocations, strict=True):
        history = context["recent"]
        assert history[-1]["text"] == recent[-1]["text"]
        assert len(history) > 24
        assert len(history) < len(recent)
        assert 300_000 <= invocation.context["history_tokens"] < invocation.context["budget"]
        assert invocation.context["history_truncated"]
