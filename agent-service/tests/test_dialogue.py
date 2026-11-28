import json

from app.contract import RecentTurn
from app.dialogue import DialogueRequest, Discussion, NodeContext, respond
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


def test_explicit_request_for_systematic_study_can_route_to_existing_planner():
    provider = Model([decision(action="study", evidence="排个学习路线", focus="斯多葛主义")])
    result = respond(DialogueRequest(text="帮我排个学习路线，系统地学斯多葛主义"), provider)
    assert result.action == "study"
    assert result.goal == "斯多葛主义"
    assert len(provider.inputs) == 1


def test_discussion_closes_only_after_user_explicitly_says_it_is_resolved():
    previous = Discussion(originalQuestion="怎么判断？", situation="", tension="", outcome="")
    provider = Model([])
    result = respond(DialogueRequest(text="这个问题想清楚了。", previous=previous), provider)
    assert result.discussion.resolved
    assert provider.inputs == []
