CREATE TABLE teaching_workflow.dialogue_memory_segments (
    owner_id UUID NOT NULL REFERENCES app.users(id) ON DELETE CASCADE,
    conversation_id UUID NOT NULL REFERENCES app.conversations(id) ON DELETE CASCADE,
    topic_id UUID NOT NULL,
    first_message_id UUID NOT NULL REFERENCES app.conversation_messages(id) ON DELETE CASCADE,
    last_message_id UUID NOT NULL REFERENCES app.conversation_messages(id) ON DELETE CASCADE,
    message_ids UUID[] NOT NULL,
    entries JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (owner_id, conversation_id, topic_id, first_message_id)
);

ALTER TABLE teaching_workflow.dialogue_memory_segments ENABLE ROW LEVEL SECURITY;
ALTER TABLE teaching_workflow.dialogue_memory_segments FORCE ROW LEVEL SECURITY;
CREATE POLICY dialogue_memory_owner ON teaching_workflow.dialogue_memory_segments
    USING (owner_id = nullif(current_setting('teaching.owner_id', true), '')::uuid)
    WITH CHECK (owner_id = nullif(current_setting('teaching.owner_id', true), '')::uuid);

DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'teaching_runtime') THEN
        GRANT SELECT, INSERT ON teaching_workflow.dialogue_memory_segments TO teaching_runtime;
    END IF;
END $$;
