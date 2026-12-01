"""Python Learning Workflow. Each state change and its evidence commit together."""

from contextlib import contextmanager
from uuid import UUID, uuid4

from . import service
from .contract import AgentRequest, Facts, Judgement, TermFact
from .provider import LlmUnavailable
from .teaching_store import PostgresTeachingStore


class WorkflowError(Exception):
    def __init__(self, status: int, code: str, message: str):
        self.status = status
        self.code = code
        self.message = message


class StudyWorkflow:
    def __init__(self, store: PostgresTeachingStore, owner: UUID):
        self.store = store
        self.owner = owner

    @contextmanager
    def _transaction(self):
        with self.store._connect() as conn:
            conn.execute("select set_config('app.uid', %s, true), set_config('teaching.owner_id', %s, true)",
                         (str(self.owner), str(self.owner)))
            yield conn

    def _serialize(self, conn, key: str):
        conn.execute("select pg_advisory_xact_lock(hashtextextended(%s, 0))", (f"{self.owner}:{key}",))

    def _term(self, conn, term):
        row = conn.execute("select * from teaching_workflow.term_fact(%s)", (term,)).fetchone()
        if row is None:
            raise WorkflowError(404, "TERM_NOT_FOUND", "术语不存在")
        return row

    def _session(self, conn, session):
        row = conn.execute("""
            select target_term_id, current_term_id, status, back_edge_enabled
            from teaching_workflow.study_sessions where owner_id = %s and id = %s
            """, (self.owner, session)).fetchone()
        if row is None:
            raise WorkflowError(404, "SESSION_NOT_FOUND", "会话不存在")
        return row

    def _order(self, conn, target):
        edges = {}
        for before, after in conn.execute("select * from teaching_workflow.plan_prerequisites(%s)", (target,)):
            edges.setdefault(after, []).append(before)
        # Postorder DFS, with a set to guard historical plan graphs containing cycles.
        seen, order = set(), []
        stack = [(target, False)]
        while stack:
            node, visited = stack.pop()
            if visited:
                order.append(node)
            elif node not in seen:
                seen.add(node)
                stack.append((node, True))
                stack.extend((p, False) for p in reversed(edges.get(node, [])))
        return order

    def _pending(self, conn, target):
        return next((term for term in self._order(conn, target)
                     if self._term(conn, term)[0] not in ("confirmed", "declared_known")), None)

    def start(self, target):
        with self._transaction() as conn:
            self._serialize(conn, f"start:{target}")
            self._term(conn, target)
            row = conn.execute("""
                select id from teaching_workflow.study_sessions
                where owner_id = %s and target_term_id = %s and status = 'active'
                order by last_active_at desc, id limit 1
                """, (self.owner, target)).fetchone()
            if row:
                return self._view(conn, row[0])
            session = uuid4()
            first = self._pending(conn, target) or target
            conn.execute("""
                insert into teaching_workflow.study_sessions (id, owner_id, target_term_id, current_term_id)
                values (%s, %s, %s, %s)
                """, (session, self.owner, target, first))
            return self._view(conn, session)

    def get(self, session):
        with self._transaction() as conn:
            return self._view(conn, session)

    def _view(self, conn, session):
        target, current, status, back_edge = self._session(conn, session)
        view = {"sessionId": session, "targetTermId": target, "status": status, "backEdgeEnabled": back_edge}
        if current is not None:
            term_status = self._term(conn, current)[0]
            view.update(currentTermId=current, currentTermStatus=term_status)
            if term_status == "judging":
                evidence = self._latest_pass(conn, current)
                if evidence is not None:
                    view["pendingRecitationId"] = evidence
        return view

    def advance(self, session):
        with self._transaction() as conn:
            self._serialize(conn, f"session:{session}")
            target, current, status, _ = self._session(conn, session)
            if status != "active":
                raise WorkflowError(409, "SESSION_NOT_ACTIVE", f"会话已结束：{status}")
            if current is not None:
                self._serialize(conn, f"term:{current}")
                if self._term(conn, current)[0] != "confirmed":
                    raise WorkflowError(409, "STALL_NOT_CONFIRMED", "当前术语尚未确认掌握，不能推进")
            upcoming = self._pending(conn, target)
            conn.execute("""
                update teaching_workflow.study_sessions set current_term_id = %s, status = %s,
                   version = version + 1, last_active_at = now() where owner_id = %s and id = %s
                """, (upcoming, "active" if upcoming else "completed", self.owner, session))
            if upcoming is None:
                return {"sessionId": session, "completed": True, "message": "该目标的全部前置节点已确认"}
            return {"sessionId": session, "completed": False, "currentTermId": upcoming}

    def adopt(self, conversation, version, session):
        with self._transaction() as conn:
            self._session(conn, session)
            row = conn.execute("select plan from teaching_workflow.adopt_plan(%s, %s, %s)",
                               (conversation, version, session)).fetchone()
            if row is None:
                raise WorkflowError(409, "PLAN_NOT_PENDING", "路径已处理或已不存在，请刷新对话")
            if isinstance(row[0], dict) and not self.store.insert_plan(
                    conn, self.owner, conversation, session, version, row[0]):
                raise WorkflowError(409, "PLAN_VERSION_CONFLICT", "已采用的计划版本内容不同")

    def _latest_pass(self, conn, term):
        row = conn.execute("""
            select r.id from teaching_workflow.recitations r
            join teaching_workflow.judgements j on j.owner_id = r.owner_id and j.recitation_id = r.id
            where r.owner_id = %s and r.term_id = %s and j.stage = 'llm' and j.verdict = 'pass'
            order by j.created_at desc, j.id desc limit 1
            """, (self.owner, term)).fetchone()
        return row[0] if row else None

    def _judgement(self, conn, recitation, stage, verdict, missing=(), detail=None):
        from psycopg.types.json import Jsonb
        conn.execute("""
            insert into teaching_workflow.judgements
                (id, owner_id, recitation_id, stage, verdict, missing_elements, reason)
            values (%s, %s, %s, %s, %s, %s, %s)
            """, (uuid4(), self.owner, recitation, stage, verdict, Jsonb(list(missing)), detail))

    def _existing(self, conn, term, session, text, key, status):
        row = conn.execute("""
            select r.id, r.term_id, r.session_id, r.text, j.missing_elements
            from teaching_workflow.recitations r left join teaching_workflow.judgements j
              on j.owner_id = r.owner_id and j.recitation_id = r.id and j.stage = 'llm'
            where r.owner_id = %s and r.idempotency_key = %s order by j.created_at desc, j.id desc limit 1
            """, (self.owner, key)).fetchone()
        if row is None:
            return None
        if row[1:4] != (term, session, text):
            raise WorkflowError(409, "IDEMPOTENCY_CONFLICT", "此请求标识已用于另一条复述")
        return self._restatement_result(term, row[0], status, row[4] or [])

    @staticmethod
    def _restatement_result(term, recitation, status, missing):
        result = {"termId": term, "recitationId": recitation, "status": status,
                  "userActionRequired": "confirm_mastery" if status == "judging" else "revise"}
        if missing:
            result["missingElements"] = missing
        return result

    def _check_session_term(self, conn, session, term):
        if session is not None:
            _, current, status, _ = self._session(conn, session)
            if status != "active" or current != term:
                raise WorkflowError(409, "SESSION_POSITION_CHANGED", "当前学习节点已变化，请刷新")

    def restate(self, term, session, text, key, provider_factory):
        with self._transaction() as conn:
            status, version, name, definition = self._term(conn, term)
            existing = self._existing(conn, term, session, text, key, status)
            if existing is not None:
                return existing
            self._check_session_term(conn, session, term)
            if status != "explained":
                raise WorkflowError(409, "INVALID_TRANSITION", "只有已解释的术语可以提交复述")

        # The model runs outside the transaction. Recheck the term version before committing.
        verdict, missing, detail = self._judge(name, definition, text, provider_factory)
        with self._transaction() as conn:
            if session is not None:
                self._serialize(conn, f"session:{session}")
            self._serialize(conn, f"term:{term}")
            self._serialize(conn, f"recitation:{key}")
            status, latest_version, *_ = self._term(conn, term)
            existing = self._existing(conn, term, session, text, key, status)
            if existing is not None:
                return existing
            self._check_session_term(conn, session, term)
            if version != latest_version or status != "explained":
                raise WorkflowError(409, "INVALID_TRANSITION", "状态已被并发修改，请刷新")
            recitation = uuid4()
            conn.execute("""
                insert into teaching_workflow.recitations (id, owner_id, session_id, term_id, text, idempotency_key)
                values (%s, %s, %s, %s, %s, %s)
                """, (recitation, self.owner, session, term, text, key))
            self._judgement(conn, recitation, "kernel", "pass")
            self._judgement(conn, recitation, "llm", verdict, missing, detail)
            following = {"pass": "judging", "fail": "explained", "blocked": "blocked"}[verdict]
            if following != status:
                self._transition(conn, term, version, status, following)
            return self._restatement_result(term, recitation, following, missing)

    @staticmethod
    def _judge(name, definition, text, provider_factory):
        if provider_factory is None:
            return "blocked", [], "判定服务未启用"
        try:
            response = service.run(AgentRequest(request_id=uuid4(), role="judge", facts=Facts(
                term=TermFact(name=name, definition=definition), restatement=text)), provider_factory())
        except LlmUnavailable:
            return "blocked", [], "判定服务不可用"
        judged = response.payload
        if response.status != "ok" or not isinstance(judged, Judgement):
            return "blocked", [], "判定服务未能返回有效结果"
        passed = judged.passed and not judged.mandatory_missing
        return "pass" if passed else "fail", judged.mandatory_missing + judged.bonus_missing, judged.feedback

    def _transition(self, conn, term, version, current, following, source=None, reason=None):
        if not conn.execute("select teaching_workflow.transition_term(%s, %s, %s, %s, %s, %s)",
                            (term, version, current, following, source, reason)).fetchone()[0]:
            raise WorkflowError(409, "INVALID_TRANSITION", "无法执行此学习状态转换，请刷新")
        return {"termId": term, "status": following}

    def confirm(self, term, recitation):
        with self._transaction() as conn:
            self._serialize(conn, f"term:{term}")
            row = conn.execute("""
                select j.verdict from teaching_workflow.recitations r
                left join teaching_workflow.judgements j
                  on j.recitation_id = r.id and j.owner_id = r.owner_id and j.stage = 'llm'
                where r.owner_id = %s and r.term_id = %s and r.id = %s
                order by j.created_at desc, j.id desc limit 1
                """, (self.owner, term, recitation)).fetchone()
            if row is None:
                raise WorkflowError(404, "RECITATION_NOT_FOUND", "复述记录不存在")
            if row[0] is None:
                raise WorkflowError(409, "JUDGEMENT_MISSING", "该复述还没有判定")
            if row[0] != "pass" or self._latest_pass(conn, term) != recitation:
                raise WorkflowError(409, "JUDGEMENT_NOT_PASSED", "需要当前通过判定的复述才能确认掌握")
            status, version, *_ = self._term(conn, term)
            if status != "judging":
                raise WorkflowError(409, "INVALID_TRANSITION", "只有判定中的术语可以确认")
            result = self._transition(conn, term, version, status, "confirmed", "judgement")
            self._judgement(conn, recitation, "user", "pass")
            return result

    def change(self, term, action, session=None, reason=None):
        if action == "abandon" and not (reason or "").strip():
            raise WorkflowError(400, "REASON_REQUIRED", "搁置必须填写理由")
        with self._transaction() as conn:
            self._serialize(conn, f"term:{term}")
            status, version, *_ = self._term(conn, term)
            if action == "self-confirm" and status == "confirmed":
                return {"termId": term, "status": status}
            if action == "relearn":
                flag = conn.execute("""
                    select back_edge_enabled from teaching_workflow.study_sessions
                    where owner_id = %s and id = %s
                    """, (self.owner, session)).fetchone()
                if flag is None or not flag[0]:
                    raise WorkflowError(409, "BACKEDGE_DISABLED", "默认关闭重新学习")
            following, source, allowed = {
                "self-confirm": ("confirmed", "self", ("explained", "blocked")),
                "retry": ("explained", None, ("blocked",)),
                "relearn": ("explained", None, ("confirmed",)),
                "abandon": ("parked", None, (status,) if status != "confirmed" else ()),
            }[action]
            if status not in allowed:
                raise WorkflowError(409, "INVALID_TRANSITION", "当前术语状态不允许此操作")
            return self._transition(conn, term, version, status, following, source, reason)
