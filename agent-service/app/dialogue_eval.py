"""Opt-in live-model regression. Run with python -m app.dialogue_eval."""

from .contract import RecentTurn
from .dialogue import DialogueRequest, respond
from .harness import Harness
from .provider import DeepSeekProvider


def main() -> None:
    provider = DeepSeekProvider.from_env()
    question = "我想有纪律地工作，怎么区分合理休息和逃避，怎么区分自控和硬撑？"
    previous_turn = RecentTurn(role="you", text="做完八十分钟项目后，我在同一段文字上反复走神。")

    def run(label, request, expected_roles, expected_outcome):
        harness = Harness(provider)
        result = respond(request, provider, harness)
        roles = [entry.role for entry in harness.invocations if entry.status == "ok"]
        assert roles == expected_roles, (label, roles, harness.outcome)
        assert result.action == "reply" and harness.outcome == expected_outcome, label
        assert result.discussion.originalQuestion == question, label
        print(f"[{label}] {harness.outcome} ({harness.request_id})", flush=True)
        print(result.answer, flush=True)
        return result

    run("无额外背景", DialogueRequest(text=question), ["planner", "node"], "opened")
    first = run("有真实场景", DialogueRequest(text=question, recent=[previous_turn]), ["planner", "node"], "opened")
    local_question = "你刚才说可以先缩小任务，这个场景里能举个更小的动作吗？"
    local = run("节点小卡点", DialogueRequest(text=local_question, previous=first.discussion, nodeContext=first.nodeContext,
                recent=[RecentTurn(role="agent", text=first.answer[:800])]), ["node"], "local")
    assert local.discussion == first.discussion
    revised = run("更正主要困境", DialogueRequest(
        text="我不是在犹豫该不该休息。我真正担心的是，停下来以后明天完全接不上任务。",
        previous=local.discussion, nodeContext=local.nodeContext,
        recent=[RecentTurn(role="you", text=local_question)]), ["node", "planner"], "replanned")
    assert revised.discussion.focus != first.discussion.focus
    print("结构回归通过。人工复核回答是否以同一场景给出判断、引用已知事实、沿更正讲清恢复行动。")


if __name__ == "__main__":
    main()
