-- Move rows in place. Existing foreign keys continue to reference the same tables.
CREATE SCHEMA teaching_workflow;
REVOKE ALL ON SCHEMA teaching_workflow FROM PUBLIC;
ALTER TABLE app.study_sessions SET SCHEMA teaching_workflow;
ALTER TABLE app.recitations SET SCHEMA teaching_workflow;
ALTER TABLE app.judgements SET SCHEMA teaching_workflow;

-- The workflow can read the knowledge facts it needs through these bounded interfaces.
CREATE FUNCTION teaching_workflow.term_fact(term uuid)
RETURNS TABLE(status text, version integer, name text, definition text)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT t.status, t.version, coalesce(n.display, t.id::text), t.definition
    FROM app.terms t LEFT JOIN app.term_names n
        ON n.term_id = t.id AND n.owner_id = t.owner_id AND n.kind = 'canonical'
    WHERE t.id = term AND t.owner_id = nullif(current_setting('app.uid', true), '')::uuid
$$;

CREATE FUNCTION teaching_workflow.plan_prerequisites(target uuid)
RETURNS TABLE(source_id uuid, target_id uuid)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    WITH RECURSIVE reachable(id) AS (
        SELECT target
        UNION
        SELECT e.from_term_id FROM app.edges e JOIN reachable r ON e.to_term_id = r.id
        WHERE e.owner_id = nullif(current_setting('app.uid', true), '')::uuid
          AND e.layer = 'plan' AND e.status = 'active'
    )
    SELECT e.from_term_id, e.to_term_id FROM app.edges e JOIN reachable r ON e.to_term_id = r.id
    WHERE e.owner_id = nullif(current_setting('app.uid', true), '')::uuid
      AND e.layer = 'plan' AND e.status = 'active'
    ORDER BY e.created_at, e.id
$$;

CREATE FUNCTION teaching_workflow.transition_term(term uuid, expected integer, previous text, following text,
                                                  source text DEFAULT NULL, reason text DEFAULT NULL)
RETURNS boolean
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
DECLARE
    owner uuid := nullif(current_setting('app.uid', true), '')::uuid;
BEGIN
    IF NOT coalesce(
        (previous = 'explained' AND following IN ('judging', 'blocked') AND source IS NULL)
        OR (previous = 'judging' AND following = 'confirmed' AND source = 'judgement')
        OR (previous IN ('explained', 'blocked') AND following = 'confirmed' AND source = 'self')
        OR (previous IN ('blocked', 'confirmed') AND following = 'explained' AND source IS NULL)
        OR (previous <> 'confirmed' AND following = 'parked' AND source IS NULL AND length(btrim(reason)) > 0),
        false) THEN
        RETURN false;
    END IF;

    UPDATE app.terms SET status = following, status_changed_at = now(), updated_at = now(),
        version = version + 1,
        explained_at = CASE WHEN following = 'explained' THEN now() ELSE explained_at END,
        confirmed_at = CASE WHEN following = 'confirmed' THEN now() ELSE confirmed_at END,
        confirmed_by = CASE WHEN following = 'confirmed' THEN source ELSE confirmed_by END,
        parked_reason = CASE WHEN following = 'parked' THEN reason ELSE parked_reason END
    WHERE id = term AND owner_id = owner AND version = expected AND status = previous;
    IF NOT FOUND THEN
        RETURN false;
    END IF;
    IF following IN ('confirmed', 'parked') THEN
        UPDATE app.session_steps SET status = 'closed', closed_at = now()
        WHERE owner_id = owner AND objective_term_id = term AND status = 'open';
    END IF;
    RETURN true;
END
$$;

-- Update the conversation projection inside the same transaction as plan adoption.
CREATE FUNCTION teaching_workflow.adopt_plan(conversation uuid, message uuid, session uuid)
RETURNS TABLE(plan jsonb)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
DECLARE
    owner uuid := nullif(current_setting('app.uid', true), '')::uuid;
BEGIN
    PERFORM 1 FROM teaching_workflow.study_sessions s WHERE s.id = session AND s.owner_id = owner;
    IF NOT FOUND THEN
        RETURN;
    END IF;
    PERFORM 1 FROM app.conversations c WHERE c.id = conversation AND c.owner_id = owner FOR UPDATE;
    IF NOT FOUND THEN
        RETURN;
    END IF;
    RETURN QUERY
        UPDATE app.conversation_messages m
        SET meta = m.meta || jsonb_build_object('state', 'done', 'acceptedSessionId', session::text,
                                                'acceptedAt', statement_timestamp())
        WHERE m.id = message AND m.owner_id = owner AND m.conversation_id = conversation
          AND m.role = 'plan' AND m.meta->>'state' = 'pending'
        RETURNING m.meta->'plan';
    IF FOUND THEN
        UPDATE app.conversations c SET current_session_id = session, last_recitation_id = NULL, updated_at = now()
        WHERE c.id = conversation AND c.owner_id = owner;
    ELSE
        RETURN QUERY SELECT m.meta->'plan' FROM app.conversation_messages m
        WHERE m.id = message AND m.owner_id = owner AND m.conversation_id = conversation
          AND m.role = 'plan' AND m.meta->>'state' = 'done'
          AND m.meta->>'acceptedSessionId' = session::text;
    END IF;
END
$$;

REVOKE EXECUTE ON ALL FUNCTIONS IN SCHEMA teaching_workflow FROM PUBLIC;
DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'app_business') THEN
        GRANT USAGE ON SCHEMA teaching_workflow TO app_business;
    END IF;
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'teaching_runtime') THEN
        GRANT USAGE ON SCHEMA teaching_workflow TO teaching_runtime;
        GRANT SELECT, INSERT, UPDATE ON teaching_workflow.study_sessions TO teaching_runtime;
        GRANT SELECT, INSERT ON teaching_workflow.recitations, teaching_workflow.judgements TO teaching_runtime;
        GRANT EXECUTE ON ALL FUNCTIONS IN SCHEMA teaching_workflow TO teaching_runtime;
    END IF;
END
$$;
