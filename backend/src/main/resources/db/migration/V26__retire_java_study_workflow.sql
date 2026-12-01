-- A validated explanation and its teaching step commit in the same transaction.
CREATE FUNCTION teaching_workflow.accept_explanation(term uuid)
RETURNS text
LANGUAGE plpgsql SET search_path = pg_catalog AS $$
DECLARE
    owner uuid := nullif(current_setting('app.uid', true), '')::uuid;
    current_status text;
BEGIN
    SELECT t.status INTO current_status
    FROM app.terms t WHERE t.owner_id = owner AND t.id = term FOR UPDATE;
    IF NOT FOUND THEN
        RETURN 'missing';
    END IF;
    IF current_status = 'queued' THEN
        UPDATE app.terms SET status = 'explained', explained_at = now(),
            status_changed_at = now(), updated_at = now(), version = version + 1
        WHERE owner_id = owner AND id = term;
        RETURN 'explained';
    END IF;
    RETURN current_status;
END
$$;

REVOKE EXECUTE ON FUNCTION teaching_workflow.accept_explanation(uuid) FROM PUBLIC;
DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'app_business') THEN
        GRANT EXECUTE ON FUNCTION teaching_workflow.accept_explanation(uuid) TO app_business;
        REVOKE INSERT, UPDATE, DELETE, TRUNCATE ON teaching_workflow.study_sessions,
            teaching_workflow.recitations, teaching_workflow.judgements FROM app_business;
    END IF;
    -- Older deployments could have applied V17 before provisioning the runtime role.
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'teaching_runtime') THEN
        GRANT USAGE ON SCHEMA teaching_workflow TO teaching_runtime;
        GRANT SELECT, INSERT, UPDATE ON teaching_workflow.study_sessions TO teaching_runtime;
        GRANT SELECT, INSERT ON teaching_workflow.recitations, teaching_workflow.judgements TO teaching_runtime;
        GRANT EXECUTE ON FUNCTION teaching_workflow.term_fact(uuid),
            teaching_workflow.plan_prerequisites(uuid),
            teaching_workflow.transition_term(uuid, integer, text, text, text, text),
            teaching_workflow.adopt_plan(uuid, uuid, uuid) TO teaching_runtime;
    END IF;
END
$$;
