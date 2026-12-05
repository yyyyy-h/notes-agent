CREATE TABLE app.library_folders (
    id UUID PRIMARY KEY,
    owner_id UUID NOT NULL REFERENCES app.users(id) ON DELETE CASCADE,
    parent_id UUID,
    name TEXT NOT NULL CHECK (char_length(name) BETWEEN 1 AND 80),
    UNIQUE (id, owner_id),
    FOREIGN KEY (parent_id, owner_id) REFERENCES app.library_folders(id, owner_id)
);

CREATE UNIQUE INDEX library_folder_sibling_name
    ON app.library_folders(owner_id, parent_id, lower(name)) NULLS NOT DISTINCT;

ALTER TABLE app.library_folders ENABLE ROW LEVEL SECURITY;
CREATE POLICY library_folders_owner ON app.library_folders
    USING (owner_id = nullif(current_setting('app.uid', true), '')::uuid)
    WITH CHECK (owner_id = nullif(current_setting('app.uid', true), '')::uuid);

ALTER TABLE app.library_files ADD COLUMN folder_id UUID,
    ADD CONSTRAINT library_file_folder FOREIGN KEY (folder_id, owner_id)
        REFERENCES app.library_folders(id, owner_id);
CREATE INDEX library_files_by_folder ON app.library_files(owner_id, folder_id, created_at DESC, id);

DO $$ BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'app_business') THEN
        GRANT SELECT, INSERT, UPDATE, DELETE ON app.library_folders TO app_business;
    END IF;
END $$;
