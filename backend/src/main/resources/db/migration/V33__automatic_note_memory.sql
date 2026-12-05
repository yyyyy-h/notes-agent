ALTER TABLE app.notebooks ADD COLUMN auto_update_memory BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE app.notes ADD COLUMN auto_memory_paused BOOLEAN NOT NULL DEFAULT false,
    ADD COLUMN memory_revision UUID, ADD COLUMN memory_zone TEXT NOT NULL DEFAULT 'UTC';

ALTER TABLE app.user_memory ADD COLUMN origin_note_id UUID REFERENCES app.notes(id) ON DELETE CASCADE,
    ADD COLUMN memory_key TEXT, ADD COLUMN note_revision UUID, ADD COLUMN expires_on DATE,
    ADD COLUMN supersedes UUID REFERENCES app.user_memory(id) ON DELETE SET NULL;
CREATE UNIQUE INDEX user_memory_note_key ON app.user_memory(owner_id, origin_note_id, memory_key);
CREATE INDEX user_memory_supersedes ON app.user_memory(owner_id, supersedes) WHERE supersedes IS NOT NULL;

CREATE TABLE app.note_memory_jobs (
    note_id UUID PRIMARY KEY REFERENCES app.notes(id) ON DELETE CASCADE,
    owner_id UUID NOT NULL REFERENCES app.users(id) ON DELETE CASCADE,
    revision UUID NOT NULL,
    next_attempt TIMESTAMPTZ NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX note_memory_jobs_due ON app.note_memory_jobs(next_attempt);
ALTER TABLE app.note_memory_jobs ENABLE ROW LEVEL SECURITY;
CREATE POLICY note_memory_jobs_owner ON app.note_memory_jobs
    USING (owner_id = nullif(current_setting('app.uid', true), '')::uuid)
    WITH CHECK (owner_id = nullif(current_setting('app.uid', true), '')::uuid);

CREATE VIEW app.note_memory_sources WITH (security_invoker = true) AS
    SELECT n.id, n.owner_id, n.memory_revision, n.memory_zone FROM app.notes n
    JOIN app.notebooks b ON b.id = n.notebook_id AND b.owner_id = n.owner_id
    WHERE n.deleted_at IS NULL AND n.status = 'active' AND b.auto_update_memory
        AND NOT n.auto_memory_paused AND coalesce(n.personal_context, b.use_for_personal_context, false);

CREATE FUNCTION app.version_note_for_memory() RETURNS trigger LANGUAGE plpgsql SET search_path = pg_catalog AS $$
BEGIN
    IF TG_OP = 'INSERT' OR ROW(NEW.title, NEW.body, NEW.body_format, NEW.status, NEW.notebook_id)
            IS DISTINCT FROM ROW(OLD.title, OLD.body, OLD.body_format, OLD.status, OLD.notebook_id) THEN
        NEW.memory_revision := gen_random_uuid();
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER version_note_for_memory BEFORE INSERT OR UPDATE ON app.notes
    FOR EACH ROW EXECUTE FUNCTION app.version_note_for_memory();

CREATE FUNCTION app.enqueue_note_memory() RETURNS trigger LANGUAGE plpgsql SET search_path = pg_catalog AS $$
BEGIN
    IF (TG_OP = 'INSERT' OR NEW.memory_revision IS DISTINCT FROM OLD.memory_revision)
            AND EXISTS (SELECT 1 FROM app.note_memory_sources s WHERE s.id = NEW.id AND s.owner_id = NEW.owner_id) THEN
        INSERT INTO app.note_memory_jobs(note_id, owner_id, revision, next_attempt)
        VALUES (NEW.id, NEW.owner_id, NEW.memory_revision, clock_timestamp() + interval '2 seconds')
        ON CONFLICT (note_id) DO UPDATE SET revision = excluded.revision, next_attempt = excluded.next_attempt, attempts = 0;
    END IF;
    RETURN NULL;
END $$;

CREATE TRIGGER enqueue_note_memory AFTER INSERT OR UPDATE ON app.notes
    FOR EACH ROW EXECUTE FUNCTION app.enqueue_note_memory();

CREATE FUNCTION app.claim_note_memory() RETURNS SETOF app.note_memory_jobs
LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog AS $$
    WITH due AS (
        SELECT note_id FROM app.note_memory_jobs WHERE next_attempt <= clock_timestamp()
        ORDER BY next_attempt, note_id LIMIT 1 FOR UPDATE SKIP LOCKED
    )
    UPDATE app.note_memory_jobs j SET attempts = j.attempts + 1, next_attempt = clock_timestamp() + interval '5 minutes'
    FROM due WHERE j.note_id = due.note_id RETURNING j.*;
$$;

REVOKE ALL ON FUNCTION app.claim_note_memory() FROM PUBLIC;
DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'app_business') THEN
        GRANT SELECT ON app.note_memory_sources TO app_business;
        GRANT SELECT, INSERT, UPDATE, DELETE ON app.note_memory_jobs TO app_business;
        GRANT EXECUTE ON FUNCTION app.claim_note_memory() TO app_business;
    END IF;
END $$;
