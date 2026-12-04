ALTER TABLE app.conversation_messages
    ADD COLUMN task_attempt UUID,
    ADD COLUMN task_started_at TIMESTAMPTZ,
    ADD COLUMN task_stage TEXT,
    ADD COLUMN task_note JSONB,
    ADD COLUMN task_result JSONB,
    ADD COLUMN task_error TEXT;
