-- ============================================================
-- V5 · 学习会话 / 复述 / 判定记录（切片 3a：状态机骨架）
-- ============================================================
-- 设计要点：
--   1. 会话只存**位点**（当前在教哪个术语），不存派生状态（frontier、可用动作），
--      派生数据由术语状态与边推导——避免两处真相。
--   2. `judgements` 一次复述可有多条（内核/LLM/用户），**只追加**：
--      用户推翻 LLM 判定时不是覆盖，而是新增一条并指向被推翻的那条（D7）。
--   3. `back_edge_enabled` 默认 false：`已确认 → 待复述` 这条回边是**预留但禁用**（D8/M4）。

CREATE TABLE app.study_sessions (
    id               UUID PRIMARY KEY,
    owner_id         UUID NOT NULL REFERENCES app.users (id) ON DELETE CASCADE,
    target_term_id   UUID NOT NULL REFERENCES app.terms (id) ON DELETE CASCADE,
    status           TEXT NOT NULL DEFAULT 'active',
    current_term_id  UUID REFERENCES app.terms (id) ON DELETE SET NULL,
    back_edge_enabled BOOLEAN NOT NULL DEFAULT false,
    version          INT NOT NULL DEFAULT 0,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_active_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT study_sessions_status_chk CHECK (status IN ('active', 'paused', 'completed', 'abandoned'))
);

CREATE INDEX study_sessions_owner_idx ON app.study_sessions (owner_id, status);

CREATE TABLE app.recitations (
    id              UUID PRIMARY KEY,
    owner_id        UUID NOT NULL REFERENCES app.users (id) ON DELETE CASCADE,
    session_id      UUID REFERENCES app.study_sessions (id) ON DELETE SET NULL,
    term_id         UUID NOT NULL REFERENCES app.terms (id) ON DELETE CASCADE,
    text            TEXT NOT NULL,
    idempotency_key TEXT NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT recitations_idem_unique UNIQUE (owner_id, idempotency_key),
    CONSTRAINT recitations_text_len CHECK (char_length(text) BETWEEN 1 AND 5000)
);

CREATE INDEX recitations_term_idx ON app.recitations (owner_id, term_id);

CREATE TABLE app.judgements (
    id            UUID PRIMARY KEY,
    owner_id      UUID NOT NULL REFERENCES app.users (id) ON DELETE CASCADE,
    recitation_id UUID NOT NULL REFERENCES app.recitations (id) ON DELETE CASCADE,
    stage         TEXT NOT NULL,
    verdict       TEXT NOT NULL,
    missing_elements JSONB,
    rubric_version   INT,
    model_id         TEXT,
    override_of      UUID REFERENCES app.judgements (id) ON DELETE SET NULL,
    reason           TEXT,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT judgements_stage_chk CHECK (stage IN ('kernel', 'llm', 'user')),
    CONSTRAINT judgements_verdict_chk CHECK (verdict IN ('pass', 'fail', 'blocked'))
);

CREATE INDEX judgements_recitation_idx ON app.judgements (recitation_id, created_at);

-- ---------- RLS ----------
ALTER TABLE app.study_sessions ENABLE ROW LEVEL SECURITY;
ALTER TABLE app.recitations    ENABLE ROW LEVEL SECURITY;
ALTER TABLE app.judgements     ENABLE ROW LEVEL SECURITY;

CREATE POLICY study_sessions_owner_isolation ON app.study_sessions FOR ALL
    USING (owner_id = nullif(current_setting('app.uid', true), '')::uuid)
    WITH CHECK (owner_id = nullif(current_setting('app.uid', true), '')::uuid);

CREATE POLICY recitations_owner_isolation ON app.recitations FOR ALL
    USING (owner_id = nullif(current_setting('app.uid', true), '')::uuid)
    WITH CHECK (owner_id = nullif(current_setting('app.uid', true), '')::uuid);

CREATE POLICY judgements_owner_isolation ON app.judgements FOR ALL
    USING (owner_id = nullif(current_setting('app.uid', true), '')::uuid)
    WITH CHECK (owner_id = nullif(current_setting('app.uid', true), '')::uuid);

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'app_business') THEN
        EXECUTE 'GRANT SELECT, INSERT, UPDATE, DELETE ON app.study_sessions TO app_business';
        EXECUTE 'GRANT SELECT, INSERT, UPDATE, DELETE ON app.recitations TO app_business';
        EXECUTE 'GRANT SELECT, INSERT, UPDATE, DELETE ON app.judgements TO app_business';
        RAISE NOTICE 'V5: granted app_business on study tables';
    ELSE
        RAISE NOTICE 'V5: role app_business 未创建，跳过授权';
    END IF;
END
$$;
