CREATE TABLE app.learning_preferences (
    owner_id UUID PRIMARY KEY REFERENCES app.users(id) ON DELETE CASCADE,
    structure VARCHAR(300) NOT NULL,
    examples VARCHAR(300) NOT NULL,
    pace VARCHAR(300) NOT NULL
);

ALTER TABLE app.learning_preferences ENABLE ROW LEVEL SECURITY;
CREATE POLICY learning_preferences_owner ON app.learning_preferences
    USING (owner_id = nullif(current_setting('app.uid', true), '')::uuid)
    WITH CHECK (owner_id = nullif(current_setting('app.uid', true), '')::uuid);

DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'app_business') THEN
        GRANT SELECT, INSERT, UPDATE ON app.learning_preferences TO app_business;
    END IF;
END $$;
