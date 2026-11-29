CREATE TABLE app.study_intent_handoffs (
    id UUID PRIMARY KEY,
    owner_id UUID NOT NULL REFERENCES app.users(id) ON DELETE CASCADE,
    conversation_id UUID NOT NULL REFERENCES app.conversations(id) ON DELETE CASCADE,
    goal TEXT NOT NULL,
    intent JSONB NOT NULL CHECK (jsonb_typeof(intent) = 'object')
);

ALTER TABLE app.study_intent_handoffs ENABLE ROW LEVEL SECURITY;
CREATE POLICY study_intent_handoff_owner ON app.study_intent_handoffs
    USING (owner_id = nullif(current_setting('app.uid', true), '')::uuid)
    WITH CHECK (owner_id = nullif(current_setting('app.uid', true), '')::uuid);

DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'app_business') THEN
        GRANT SELECT, INSERT ON app.study_intent_handoffs TO app_business;
    END IF;
END $$;
