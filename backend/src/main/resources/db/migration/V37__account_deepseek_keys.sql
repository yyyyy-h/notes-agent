CREATE TABLE app.account_deepseek_keys (
    owner_id UUID PRIMARY KEY REFERENCES app.users(id) ON DELETE CASCADE,
    encrypted_key BYTEA NOT NULL,
    model TEXT NOT NULL CHECK (model IN ('deepseek-flash', 'deepseek-v4-pro')),
    enabled BOOLEAN NOT NULL
);

ALTER TABLE app.account_deepseek_keys ENABLE ROW LEVEL SECURITY;
CREATE POLICY account_deepseek_keys_owner ON app.account_deepseek_keys
    USING (owner_id = nullif(current_setting('app.uid', true), '')::uuid)
    WITH CHECK (owner_id = nullif(current_setting('app.uid', true), '')::uuid);

DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'app_business') THEN
        GRANT SELECT, INSERT, UPDATE, DELETE ON app.account_deepseek_keys TO app_business;
    END IF;
END $$;
