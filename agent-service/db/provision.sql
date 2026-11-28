\set ON_ERROR_STOP on
\getenv teaching_password TEACHING_DB_PASSWORD
SELECT 'CREATE ROLE teaching_runtime LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS'
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'teaching_runtime') \gexec
SELECT format('ALTER ROLE teaching_runtime PASSWORD %L', :'teaching_password') \gexec

BEGIN;
CREATE SCHEMA IF NOT EXISTS teaching;
REVOKE ALL ON SCHEMA teaching FROM PUBLIC;
GRANT USAGE ON SCHEMA teaching TO teaching_runtime;

CREATE TABLE IF NOT EXISTS teaching.lesson_scenes (
    owner_id uuid NOT NULL,
    conversation_id uuid NOT NULL,
    session_id uuid NOT NULL,
    term_id uuid NOT NULL,
    explanation text NOT NULL CHECK (length(explanation) BETWEEN 1 AND 16000),
    teaching_task jsonb,
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (owner_id, conversation_id, session_id, term_id)
);

ALTER TABLE teaching.lesson_scenes ENABLE ROW LEVEL SECURITY;
ALTER TABLE teaching.lesson_scenes FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS lesson_scene_owner ON teaching.lesson_scenes;
CREATE POLICY lesson_scene_owner ON teaching.lesson_scenes
    USING (owner_id = nullif(current_setting('teaching.owner_id', true), '')::uuid)
    WITH CHECK (owner_id = nullif(current_setting('teaching.owner_id', true), '')::uuid);
GRANT SELECT, INSERT, UPDATE ON teaching.lesson_scenes TO teaching_runtime;

CREATE TABLE IF NOT EXISTS teaching.plan_versions (
    owner_id uuid NOT NULL,
    conversation_id uuid NOT NULL,
    session_id uuid NOT NULL,
    version_id uuid NOT NULL,
    plan jsonb NOT NULL CHECK (jsonb_typeof(plan) = 'object'),
    PRIMARY KEY (owner_id, conversation_id, session_id, version_id)
);

ALTER TABLE teaching.plan_versions ENABLE ROW LEVEL SECURITY;
ALTER TABLE teaching.plan_versions FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS plan_version_owner ON teaching.plan_versions;
CREATE POLICY plan_version_owner ON teaching.plan_versions
    USING (owner_id = nullif(current_setting('teaching.owner_id', true), '')::uuid)
    WITH CHECK (owner_id = nullif(current_setting('teaching.owner_id', true), '')::uuid);
GRANT SELECT, INSERT ON teaching.plan_versions TO teaching_runtime;

CREATE TABLE IF NOT EXISTS teaching.dialogue_traces (
    owner_id uuid NOT NULL,
    request_id uuid NOT NULL,
    conversation_id uuid,
    outcome text NOT NULL,
    invocations jsonb NOT NULL CHECK (jsonb_typeof(invocations) = 'array'),
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (owner_id, request_id)
);

ALTER TABLE teaching.dialogue_traces ENABLE ROW LEVEL SECURITY;
ALTER TABLE teaching.dialogue_traces FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS dialogue_trace_owner ON teaching.dialogue_traces;
CREATE POLICY dialogue_trace_owner ON teaching.dialogue_traces
    USING (owner_id = nullif(current_setting('teaching.owner_id', true), '')::uuid)
    WITH CHECK (owner_id = nullif(current_setting('teaching.owner_id', true), '')::uuid);
GRANT SELECT, INSERT ON teaching.dialogue_traces TO teaching_runtime;
COMMIT;
