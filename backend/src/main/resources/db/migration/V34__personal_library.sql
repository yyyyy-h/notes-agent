CREATE TABLE app.library_files (
    id UUID PRIMARY KEY,
    owner_id UUID NOT NULL REFERENCES app.users(id) ON DELETE CASCADE,
    name TEXT NOT NULL,
    mime TEXT NOT NULL,
    bytes BYTEA NOT NULL,
    size INTEGER NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    status TEXT NOT NULL DEFAULT 'pending' CHECK (status IN ('pending', 'processing', 'ready', 'failed')),
    attempt INTEGER NOT NULL DEFAULT 0,
    next_attempt TIMESTAMPTZ NOT NULL DEFAULT now(),
    page_count INTEGER NOT NULL DEFAULT 0,
    warning TEXT,
    preview_pdf BYTEA,
    UNIQUE (id, owner_id),
    CHECK (size BETWEEN 1 AND 26214400 AND octet_length(bytes) = size)
);

CREATE TABLE app.library_pages (
    file_id UUID NOT NULL,
    owner_id UUID NOT NULL,
    page INTEGER NOT NULL CHECK (page > 0),
    text TEXT NOT NULL,
    PRIMARY KEY (file_id, page),
    FOREIGN KEY (file_id, owner_id) REFERENCES app.library_files(id, owner_id) ON DELETE CASCADE
);

CREATE INDEX library_owner_created ON app.library_files(owner_id, created_at DESC, id);
CREATE INDEX library_due ON app.library_files(next_attempt) WHERE status IN ('pending', 'processing');
CREATE INDEX library_page_owner ON app.library_pages(owner_id, file_id);

ALTER TABLE app.library_files ENABLE ROW LEVEL SECURITY;
ALTER TABLE app.library_pages ENABLE ROW LEVEL SECURITY;
CREATE POLICY library_files_owner ON app.library_files
    USING (owner_id = nullif(current_setting('app.uid', true), '')::uuid)
    WITH CHECK (owner_id = nullif(current_setting('app.uid', true), '')::uuid);
CREATE POLICY library_pages_owner ON app.library_pages
    USING (owner_id = nullif(current_setting('app.uid', true), '')::uuid)
    WITH CHECK (owner_id = nullif(current_setting('app.uid', true), '')::uuid);

CREATE FUNCTION app.claim_library_file() RETURNS TABLE(id UUID, owner_id UUID, attempt INTEGER)
LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog AS $$
    WITH due AS (
        SELECT f.id FROM app.library_files f WHERE f.status IN ('pending', 'processing')
            AND f.next_attempt <= clock_timestamp()
        ORDER BY f.next_attempt, f.id LIMIT 1 FOR UPDATE SKIP LOCKED
    )
    UPDATE app.library_files f SET status = 'processing', attempt = f.attempt + 1,
        next_attempt = clock_timestamp() + interval '5 minutes'
    FROM due WHERE f.id = due.id RETURNING f.id, f.owner_id, f.attempt;
$$;

REVOKE ALL ON FUNCTION app.claim_library_file() FROM PUBLIC;
DO $$ BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'app_business') THEN
        GRANT SELECT, INSERT, UPDATE, DELETE ON app.library_files, app.library_pages TO app_business;
        GRANT EXECUTE ON FUNCTION app.claim_library_file() TO app_business;
    END IF;
END $$;
