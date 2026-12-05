from uuid import uuid4

from app import profile_graph


def test_graph_evidence_uses_current_authorized_entries(monkeypatch):
    owner = uuid4()
    first = {"memoryId": str(uuid4()), "kind": "preference", "content": "Use an example",
             "observedOn": "2025-01-01", "messageId": str(uuid4())}
    second = {**first, "memoryId": str(uuid4()), "messageId": None, "noteId": str(uuid4()),
              "sourceVersion": str(uuid4()), "noteTitle": "Practice notes"}
    keys = [profile_graph.ProfileEntry.model_validate(item).episode_id(owner) for item in (first, second)]

    class Reader:
        def execute_query(self, _query, *, group, allowed, routing_):
            assert group == f"sage-profile-{owner}"
            assert routing_ == "r"
            assert keys[0] in allowed
            # Simulate a graph that has not yet reconciled a withdrawn or edited source.
            return [{"sources": keys}], None, None

    monkeypatch.setenv("PROFILE_GRAPH_URI", "bolt://graph")
    monkeypatch.setattr(profile_graph, "_reader", Reader)
    evidence = profile_graph.related_evidence(owner, [first, second])
    assert evidence[0][1]["noteTitle"] == "Practice notes"
    assert "memoryId" not in evidence[0][0]
    changed = {**second, "sourceVersion": str(uuid4())}
    assert profile_graph.related_evidence(owner, [first, changed]) == []
    assert profile_graph.related_evidence(owner, [first]) == []


def test_disconnected_graph_does_not_interrupt_dialogue(monkeypatch):
    def unavailable():
        raise OSError("unavailable")

    entries = [{"memoryId": str(uuid4()), "kind": "interest", "content": "Math",
                "observedOn": "2025-01-01"} for _ in range(2)]
    monkeypatch.setenv("PROFILE_GRAPH_URI", "bolt://graph")
    monkeypatch.setattr(profile_graph, "_reader", unavailable)
    assert profile_graph.related_evidence(uuid4(), entries) == []
