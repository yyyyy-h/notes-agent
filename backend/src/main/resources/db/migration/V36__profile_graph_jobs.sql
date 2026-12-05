CREATE TABLE app.profile_graph_jobs (
    owner_id UUID PRIMARY KEY,
    revision UUID NOT NULL DEFAULT gen_random_uuid(),
    next_attempt TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    lease_until TIMESTAMPTZ,
    lease_id UUID,
    attempts INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX profile_graph_jobs_due ON app.profile_graph_jobs(next_attempt);
ALTER TABLE app.profile_graph_jobs ENABLE ROW LEVEL SECURITY;
CREATE POLICY profile_graph_jobs_owner ON app.profile_graph_jobs
    USING (owner_id = nullif(current_setting('app.uid', true), '')::uuid);

-- A deletion still needs to remove data from the graph after the user row is gone.
CREATE FUNCTION app.enqueue_profile_graph() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    INSERT INTO app.profile_graph_jobs(owner_id)
    VALUES (CASE WHEN TG_OP = 'DELETE' THEN OLD.owner_id ELSE NEW.owner_id END)
    ON CONFLICT (owner_id) DO UPDATE SET revision = gen_random_uuid(),
        next_attempt = clock_timestamp(), attempts = 0;
    RETURN NULL;
END $$;

CREATE TRIGGER profile_graph_memory AFTER INSERT OR UPDATE OR DELETE ON app.user_memory
    FOR EACH ROW EXECUTE FUNCTION app.enqueue_profile_graph();
CREATE TRIGGER profile_graph_note AFTER UPDATE OF personal_context, auto_memory_paused, deleted_at, status,
    notebook_id, title, body, body_format OR DELETE ON app.notes
    FOR EACH ROW EXECUTE FUNCTION app.enqueue_profile_graph();
CREATE TRIGGER profile_graph_notebook AFTER UPDATE OF use_for_personal_context, auto_update_memory OR DELETE ON app.notebooks
    FOR EACH ROW EXECUTE FUNCTION app.enqueue_profile_graph();

INSERT INTO app.profile_graph_jobs(owner_id)
SELECT DISTINCT owner_id FROM app.user_memory WHERE state = 'confirmed';

CREATE FUNCTION app.claim_profile_graph() RETURNS SETOF app.profile_graph_jobs
LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog AS $$
    WITH due AS (
        SELECT owner_id FROM app.profile_graph_jobs WHERE next_attempt <= clock_timestamp()
            AND (lease_until IS NULL OR lease_until <= clock_timestamp())
        ORDER BY next_attempt, owner_id LIMIT 1 FOR UPDATE SKIP LOCKED
    )
    UPDATE app.profile_graph_jobs j SET lease_until = clock_timestamp() + interval '3 minutes',
        lease_id = gen_random_uuid(), attempts = j.attempts + 1
    FROM due WHERE j.owner_id = due.owner_id RETURNING j.*;
$$;

REVOKE ALL ON FUNCTION app.enqueue_profile_graph() FROM PUBLIC;
REVOKE ALL ON FUNCTION app.claim_profile_graph() FROM PUBLIC;
DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'app_business') THEN
        GRANT SELECT, UPDATE, DELETE ON app.profile_graph_jobs TO app_business;
        GRANT EXECUTE ON FUNCTION app.claim_profile_graph() TO app_business;
    END IF;
END $$;
