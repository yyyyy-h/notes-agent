-- ============================================================
-- V6 · 教学段（术语预算的计量单位）
-- ============================================================
-- 口径（产品负责人确认）：**一个教学段 = 一次讲解 + 对应复述**。
-- 段在"提交讲解"时开启，在"确认掌握 / 放弃"时关闭。
--
-- 为什么必须落库而不是内存计数：重试与断线重连都不能重置预算，
-- 否则"多试几次"就能绕过"每段最多 2 个新术语"（规则 2）。

CREATE TABLE app.session_steps (
    id               UUID PRIMARY KEY,
    owner_id         UUID NOT NULL REFERENCES app.users (id) ON DELETE CASCADE,
    session_id       UUID REFERENCES app.study_sessions (id) ON DELETE SET NULL,
    objective_term_id UUID NOT NULL REFERENCES app.terms (id) ON DELETE CASCADE,
    seq              BIGINT NOT NULL,
    explanation_text TEXT NOT NULL,
    new_term_count   INT NOT NULL DEFAULT 0,
    status           TEXT NOT NULL DEFAULT 'open',
    opened_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    closed_at        TIMESTAMPTZ,
    CONSTRAINT session_steps_status_chk CHECK (status IN ('open', 'closed')),
    CONSTRAINT session_steps_count_chk CHECK (new_term_count >= 0)
);

CREATE INDEX session_steps_owner_idx ON app.session_steps (owner_id, objective_term_id, status);

-- 段内引入的新术语（审计用：能回答"这一段到底引入了哪几个词"）
CREATE TABLE app.session_step_new_terms (
    step_id UUID NOT NULL REFERENCES app.session_steps (id) ON DELETE CASCADE,
    term_id UUID NOT NULL REFERENCES app.terms (id) ON DELETE CASCADE,
    PRIMARY KEY (step_id, term_id)
);

ALTER TABLE app.session_steps ENABLE ROW LEVEL SECURITY;
ALTER TABLE app.session_step_new_terms ENABLE ROW LEVEL SECURITY;

CREATE POLICY session_steps_owner_isolation ON app.session_steps FOR ALL
    USING (owner_id = nullif(current_setting('app.uid', true), '')::uuid)
    WITH CHECK (owner_id = nullif(current_setting('app.uid', true), '')::uuid);

-- 子表通过 step_id 关联，RLS 用 exists 判断归属，避免再冗余一列 owner_id
CREATE POLICY session_step_new_terms_owner_isolation ON app.session_step_new_terms FOR ALL
    USING (EXISTS (SELECT 1 FROM app.session_steps s WHERE s.id = step_id))
    WITH CHECK (EXISTS (SELECT 1 FROM app.session_steps s WHERE s.id = step_id));

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'app_business') THEN
        EXECUTE 'GRANT SELECT, INSERT, UPDATE, DELETE ON app.session_steps TO app_business';
        EXECUTE 'GRANT SELECT, INSERT, UPDATE, DELETE ON app.session_step_new_terms TO app_business';
        RAISE NOTICE 'V6: granted app_business on session_steps';
    ELSE
        RAISE NOTICE 'V6: role app_business 未创建，跳过授权';
    END IF;
END
$$;
