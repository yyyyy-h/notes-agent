CREATE TABLE app.prerequisite_return_points (
    owner_id UUID NOT NULL REFERENCES app.users(id) ON DELETE CASCADE,
    conversation_id UUID NOT NULL REFERENCES app.conversations(id) ON DELETE CASCADE,
    session_id UUID NOT NULL,
    term_id UUID NOT NULL REFERENCES app.terms(id) ON DELETE CASCADE,
    id UUID NOT NULL UNIQUE,
    question VARCHAR(2000) NOT NULL,
    step_number INTEGER CHECK (step_number BETWEEN 1 AND 6),
    prerequisite VARCHAR(100) NOT NULL,
    PRIMARY KEY (owner_id, conversation_id, session_id, term_id)
);

ALTER TABLE app.prerequisite_return_points ENABLE ROW LEVEL SECURITY;
CREATE POLICY prerequisite_return_point_owner ON app.prerequisite_return_points
    USING (owner_id = nullif(current_setting('app.uid', true), '')::uuid)
    WITH CHECK (owner_id = nullif(current_setting('app.uid', true), '')::uuid);

DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'app_business') THEN
        GRANT SELECT, INSERT, DELETE ON app.prerequisite_return_points TO app_business;
    END IF;
END $$;
