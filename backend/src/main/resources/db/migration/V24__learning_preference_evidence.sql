CREATE TABLE app.learning_preference_evidence (
    owner_id UUID NOT NULL REFERENCES app.users(id) ON DELETE CASCADE,
    conversation_id UUID NOT NULL REFERENCES app.conversations(id) ON DELETE CASCADE,
    source_message_id UUID NOT NULL REFERENCES app.conversation_messages(id) ON DELETE CASCADE,
    method TEXT NOT NULL,
    supports BOOLEAN NOT NULL,
    evidence VARCHAR(200) NOT NULL CHECK (char_length(evidence) >= 2),
    PRIMARY KEY (owner_id, source_message_id, method)
);

CREATE INDEX learning_preference_evidence_owner ON app.learning_preference_evidence (owner_id, method, conversation_id);
ALTER TABLE app.learning_preference_evidence ENABLE ROW LEVEL SECURITY;
CREATE POLICY learning_preference_evidence_owner ON app.learning_preference_evidence
    USING (owner_id = nullif(current_setting('app.uid', true), '')::uuid)
    WITH CHECK (owner_id = nullif(current_setting('app.uid', true), '')::uuid);

DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'app_business') THEN
        GRANT SELECT, INSERT ON app.learning_preference_evidence TO app_business;
    END IF;
END $$;
