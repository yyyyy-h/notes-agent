"""Python 持有的教学现场与学习计划。每次访问使用事务级租户标识。"""

import os
from dataclasses import asdict
from uuid import UUID

from .contract import NodeCorrection, NodeUnderstanding, TeachingTask
from .dialogue_memory import MemoryEntry, MemorySegment, MemoryStoreError


class TraceWriteError(RuntimeError):
    pass


class PostgresTeachingStore:
    _PLAN_KEY = "owner_id = %s and conversation_id = %s and session_id = %s and version_id = %s"

    def __init__(self, host: str, password: str) -> None:
        self.host = host
        self.password = password

    def _connect(self):
        import psycopg
        return psycopg.connect(host=self.host, dbname="notes", user="teaching_runtime",
                               password=self.password, connect_timeout=3,
                               options="-c statement_timeout=2500")

    def read(self, owner: UUID, conversation: UUID, session: UUID, term: UUID) -> tuple[str, dict | None] | None:
        with self._connect() as conn:
            conn.execute("select set_config('teaching.owner_id', %s, true)", (str(owner),))
            row = conn.execute("""
                select explanation, teaching_task from teaching.lesson_scenes
                where owner_id = %s and conversation_id = %s and session_id = %s and term_id = %s
                """, (owner, conversation, session, term)).fetchone()
            return row

    def save(self, owner: UUID, conversation: UUID, session: UUID, term: UUID,
             explanation: str, task: TeachingTask | None) -> None:
        from psycopg.types.json import Jsonb
        with self._connect() as conn:
            conn.execute("select set_config('teaching.owner_id', %s, true)", (str(owner),))
            conn.execute("""
                insert into teaching.lesson_scenes (owner_id, conversation_id, session_id, term_id, explanation, teaching_task)
                values (%s, %s, %s, %s, %s, %s)
                on conflict (owner_id, conversation_id, session_id, term_id)
                do update set explanation = excluded.explanation, teaching_task = excluded.teaching_task, updated_at = now()
                where teaching.lesson_scenes.explanation is distinct from excluded.explanation
                   or teaching.lesson_scenes.teaching_task is distinct from excluded.teaching_task
                """, (owner, conversation, session, term, explanation,
                      Jsonb(task.model_dump(mode="json", exclude_none=True)) if task else None))

    def read_plan(self, owner: UUID, conversation: UUID, session: UUID, version: UUID) -> dict | None:
        with self._connect() as conn:
            conn.execute("select set_config('teaching.owner_id', %s, true)", (str(owner),))
            row = conn.execute(f"select plan from teaching.plan_versions where {self._PLAN_KEY}",
                               (owner, conversation, session, version)).fetchone()
            return row[0] if row is not None else None

    def save_plan(self, owner: UUID, conversation: UUID, session: UUID, version: UUID, plan: dict) -> bool:
        with self._connect() as conn:
            conn.execute("select set_config('teaching.owner_id', %s, true)", (str(owner),))
            return self.insert_plan(conn, owner, conversation, session, version, plan)

    def save_dialogue_trace(self, owner: UUID, conversation: UUID | None, harness) -> None:
        from psycopg import Error
        from psycopg.types.json import Jsonb
        try:
            with self._connect() as conn:
                conn.execute("select set_config('teaching.owner_id', %s, true)", (str(owner),))
                conn.execute("""
                    insert into teaching.dialogue_traces (owner_id, request_id, conversation_id, outcome, invocations)
                    values (%s, %s, %s, %s, %s) on conflict do nothing
                    """, (owner, harness.request_id, conversation, harness.outcome,
                          Jsonb([asdict(item) for item in harness.invocations])))
        except Error as error:
            raise TraceWriteError from error

    def read_dialogue_trace(self, owner: UUID, request: UUID) -> dict | None:
        with self._connect() as conn:
            conn.execute("select set_config('teaching.owner_id', %s, true)", (str(owner),))
            row = conn.execute("""
                select outcome, invocations from teaching.dialogue_traces where owner_id = %s and request_id = %s
                """, (owner, request)).fetchone()
            return {"requestId": request, "outcome": row[0], "invocations": row[1]} if row else None

    def read_node_understanding(self, owner: UUID, conversation: UUID, scope: UUID) -> NodeUnderstanding | None:
        from psycopg import Error
        try:
            with self._connect() as conn:
                conn.execute("select set_config('teaching.owner_id', %s, true)", (str(owner),))
                row = conn.execute("""
                    select version, source_message_id, correction from teaching_workflow.node_understanding
                    where owner_id = %s and conversation_id = %s and scope_id = %s
                    order by version desc limit 1
                    """, (owner, conversation, scope)).fetchone()
                return NodeUnderstanding(version=row[0], source_message_id=row[1], correction=row[2]) if row else None
        except Error as error:
            raise MemoryStoreError from error

    def save_node_correction(self, owner: UUID, conversation: UUID, scope: UUID, version: int,
                             source: UUID, correction: NodeCorrection) -> bool:
        from psycopg import Error
        from psycopg.types.json import Jsonb
        try:
            with self._connect() as conn:
                conn.execute("select set_config('teaching.owner_id', %s, true)", (str(owner),))
                result = conn.execute("""
                    insert into teaching_workflow.node_understanding
                        (owner_id, conversation_id, scope_id, version, source_message_id, correction)
                    values (%s, %s, %s, %s, %s, %s) on conflict do nothing
                    """, (owner, conversation, scope, version, source, Jsonb(correction.model_dump())))
                return result.rowcount == 1
        except Error as error:
            raise MemoryStoreError from error

    def read_dialogue_memory(self, owner: UUID, conversation: UUID, topic: UUID) -> list[MemorySegment]:
        from psycopg import Error
        try:
            with self._connect() as conn:
                conn.execute("select set_config('teaching.owner_id', %s, true)", (str(owner),))
                rows = conn.execute("""
                    select message_ids, entries from teaching_workflow.dialogue_memory_segments
                    where owner_id = %s and conversation_id = %s and topic_id = %s
                    order by created_at desc, first_message_id desc
                    """, (owner, conversation, topic)).fetchall()
                return [MemorySegment(ids, [MemoryEntry.model_validate(entry) for entry in entries])
                        for ids, entries in rows]
        except Error as error:
            raise MemoryStoreError from error

    def save_dialogue_memory(self, owner: UUID, conversation: UUID, topic: UUID,
                             segment: MemorySegment) -> MemorySegment:
        from psycopg import Error
        from psycopg.types.json import Jsonb
        key = (owner, conversation, topic, segment.message_ids[0])
        try:
            with self._connect() as conn:
                conn.execute("select set_config('teaching.owner_id', %s, true)", (str(owner),))
                inserted = conn.execute("""
                    insert into teaching_workflow.dialogue_memory_segments
                        (owner_id, conversation_id, topic_id, first_message_id, last_message_id, message_ids, entries)
                    values (%s, %s, %s, %s, %s, %s, %s) on conflict do nothing
                    """, (*key, segment.message_ids[-1], segment.message_ids,
                          Jsonb([entry.model_dump(mode="json") for entry in segment.entries])))
                if inserted.rowcount:
                    return segment
                ids, entries = conn.execute("""
                    select message_ids, entries from teaching_workflow.dialogue_memory_segments
                    where owner_id = %s and conversation_id = %s and topic_id = %s and first_message_id = %s
                    """, key).fetchone()
                return MemorySegment(ids, [MemoryEntry.model_validate(entry) for entry in entries])
        except Error as error:
            raise MemoryStoreError from error

    @classmethod
    def insert_plan(cls, conn, owner: UUID, conversation: UUID, session: UUID, version: UUID, plan: dict) -> bool:
        from psycopg.types.json import Jsonb
        key = (owner, conversation, session, version)
        insert = conn.execute("""
            insert into teaching.plan_versions (owner_id, conversation_id, session_id, version_id, plan)
            values (%s, %s, %s, %s, %s) on conflict do nothing
            """, (*key, Jsonb(plan)))
        if insert.rowcount == 1:
            return True
        # This statement can see a concurrent insert that won the unique-key check.
        row = conn.execute(f"select plan = %s from teaching.plan_versions where {cls._PLAN_KEY}",
                           (Jsonb(plan), *key)).fetchone()
        return row is not None and row[0]


def configured_store() -> PostgresTeachingStore | None:
    host = os.environ.get("TEACHING_DB_HOST")
    password = os.environ.get("TEACHING_DB_PASSWORD")
    return PostgresTeachingStore(host, password) if host and password else None
