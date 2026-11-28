from uuid import uuid4

from app.provider import Completion, LlmUnavailable
from app.study_workflow import StudyWorkflow


def test_plan_graph_visits_prerequisites_once_including_legacy_cycles():
    lower, left, right, target = (uuid4() for _ in range(4))

    class Connection:
        def execute(self, _query, params):
            assert params == (target,)
            return [(left, target), (right, target), (lower, left), (lower, right), (target, lower)]

    assert StudyWorkflow(None, uuid4())._order(Connection(), target) == [lower, left, right, target]


def test_workflow_requires_mandatory_criteria_even_if_model_says_pass():
    class Model:
        model = "test"

        def complete(self, _system, _user):
            return Completion('{"passed":true,"mandatory_missing":["M2"],"bonus_missing":[],"feedback":"missing"}')

    assert StudyWorkflow._judge("CAS", None, "Restatement", Model) == ("fail", ["M2"], "missing")


def test_workflow_reports_blocked_if_model_is_missing():
    def unavailable():
        raise LlmUnavailable("missing configuration")

    assert StudyWorkflow._judge("CAS", None, "Restatement", unavailable)[0] == "blocked"
