import json

from app.dialogue_quality_cases import CASES
from app.dialogue_quality_eval import RUBRIC, STAGES, evaluate, summarize
from app.provider import Completion


class Subject:
    model = "subject"

    def complete(self, system, text):
        data = json.loads(text)
        if "上层规划 Agent" in system:
            return Completion(json.dumps({
                "action": "answer", "scope": "continue", "situation": "", "tension": "坚持和休息",
                "outcome": "能取舍", "intent": "", "confusion": "", "steps": [], "focus": "比较选项",
                "evidence": data["text"][:10],
            }))
        return Completion('{"answer":"可以先写半句接续提示。","local":{"confusion":"","explanationTried":""},"change":null}')


class Reviewer:
    model = "reviewer"

    def complete(self, system, text):
        groups = json.loads(text)["scoring_groups"]
        return Completion(json.dumps({
            stage: {"dimensions": {name: {"score": 2, "reason": "找到具体依据"} for name in values["rubric"]}}
            for stage, values in groups.items()
        }))


def test_evaluate_reports_planner_and_node_artifacts_and_grade_dimensions():
    result = evaluate(CASES[0], Subject(), Reviewer(), 1)
    assert result["structural_failures"] == []
    assert result["joined_roles"] == ["node"]
    assert set(result["artifacts"]) == set(STAGES) - {"node_with_stale_task", "joined_planner"}
    for stage, grade in result["grades"].items():
        assert grade["total"] == 6
        assert set(grade["dimensions"]) == set(RUBRIC[STAGES[stage]])


def test_local_only_does_not_count_absent_planner_as_a_zero():
    case = next(case for case in CASES if case.id == "local-clarification")
    result = evaluate(case, Subject(), Reviewer(), 1)
    assert result["joined_roles"] == ["node"]
    assert set(result["grades"]) == {"node_with_gold", "joined_node"}
    assert result["structural_failures"] == []
    assert summarize([result])["stages"]["joined_planner"] == {"mean_out_of_6": None, "scored": 0}


def test_invalid_judge_does_not_create_scores():
    class InvalidReviewer(Reviewer):
        def complete(self, system, text):
            return Completion("{}")

    result = evaluate(CASES[0], Subject(), InvalidReviewer(), 1)
    assert result["grades"] == {}
    assert "reviewer" in result["unavailable"]


def test_stale_task_scored_separately_from_the_standard_task():
    case = next(case for case in CASES if case.id == "core-correction")
    result = evaluate(case, Subject(), Reviewer(), 1)
    assert {"node_with_gold", "node_with_stale_task"} <= result["grades"].keys()
    assert "node_with_stale_task:missing_core_feedback" in result["structural_failures"]
