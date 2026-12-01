CREATE TABLE app.note_draft_operations (
    owner_id UUID NOT NULL REFERENCES app.users(id) ON DELETE CASCADE,
    operation_id UUID NOT NULL,
    term_id UUID NOT NULL,
    lease_id UUID,
    lease_until TIMESTAMPTZ,
    note_id UUID,
    PRIMARY KEY (owner_id, operation_id),
    CHECK ((lease_id IS NULL) = (lease_until IS NULL)),
    CHECK (note_id IS NULL OR lease_id IS NULL)
);

ALTER TABLE app.note_draft_operations ENABLE ROW LEVEL SECURITY;
CREATE POLICY note_draft_operations_owner ON app.note_draft_operations
    USING (owner_id = nullif(current_setting('app.uid', true), '')::uuid)
    WITH CHECK (owner_id = nullif(current_setting('app.uid', true), '')::uuid);

DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'app_business') THEN
        GRANT SELECT, INSERT, UPDATE ON app.note_draft_operations TO app_business;
    END IF;
END $$;
