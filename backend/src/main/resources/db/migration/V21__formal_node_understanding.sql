CREATE TABLE app.formal_node_understanding (
    owner_id UUID NOT NULL REFERENCES app.users(id) ON DELETE CASCADE,
    conversation_id UUID NOT NULL REFERENCES app.conversations(id) ON DELETE CASCADE,
    session_id UUID NOT NULL,
    term_id UUID NOT NULL REFERENCES app.terms(id) ON DELETE CASCADE,
    version INTEGER NOT NULL CHECK (version > 0),
    source_message_id UUID NOT NULL REFERENCES app.conversation_messages(id) ON DELETE CASCADE,
    evidence TEXT NOT NULL CHECK (char_length(evidence) BETWEEN 2 AND 200),
    understood TEXT NOT NULL CHECK (char_length(understood) <= 300),
    blocker TEXT NOT NULL CHECK (char_length(blocker) BETWEEN 1 AND 300),
    PRIMARY KEY (owner_id, conversation_id, session_id, term_id, version),
    UNIQUE (owner_id, conversation_id, session_id, term_id, source_message_id)
);

ALTER TABLE app.formal_node_understanding ENABLE ROW LEVEL SECURITY;
CREATE POLICY formal_node_understanding_owner ON app.formal_node_understanding
    USING (owner_id = nullif(current_setting('app.uid', true), '')::uuid)
    WITH CHECK (owner_id = nullif(current_setting('app.uid', true), '')::uuid);

DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'app_business') THEN
        GRANT SELECT, INSERT ON app.formal_node_understanding TO app_business;
    END IF;
END $$;
