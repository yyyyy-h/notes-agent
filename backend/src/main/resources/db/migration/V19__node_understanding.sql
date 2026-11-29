CREATE TABLE teaching_workflow.node_understanding (
    owner_id UUID NOT NULL REFERENCES app.users(id) ON DELETE CASCADE,
    conversation_id UUID NOT NULL REFERENCES app.conversations(id) ON DELETE CASCADE,
    scope_id UUID NOT NULL,
    version INT NOT NULL CHECK (version > 0),
    source_message_id UUID NOT NULL REFERENCES app.conversation_messages(id) ON DELETE CASCADE,
    correction JSONB NOT NULL,
    PRIMARY KEY (owner_id, conversation_id, scope_id, version),
    UNIQUE (owner_id, conversation_id, scope_id, source_message_id)
);

ALTER TABLE teaching_workflow.node_understanding ENABLE ROW LEVEL SECURITY;
ALTER TABLE teaching_workflow.node_understanding FORCE ROW LEVEL SECURITY;
CREATE POLICY node_understanding_owner ON teaching_workflow.node_understanding
    USING (owner_id = nullif(current_setting('teaching.owner_id', true), '')::uuid)
    WITH CHECK (owner_id = nullif(current_setting('teaching.owner_id', true), '')::uuid);

DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'teaching_runtime') THEN
        GRANT SELECT, INSERT ON teaching_workflow.node_understanding TO teaching_runtime;
    END IF;
END $$;
