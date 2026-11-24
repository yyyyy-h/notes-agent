-- ============================================================
-- V14 · 笔记本（笔记分层）
-- ============================================================
-- 为什么单独建表而不是给 notes 加个字符串字段：
--   · 笔记本要能改名、排序，改名不该影响已有的笔记；
--   · 笔记本也是租户数据，放同一套 RLS 里最省心。
--
-- notebook_id 允许为空 = "未分类"，历史笔记不用迁移。

CREATE TABLE app.notebooks (
    id         UUID PRIMARY KEY,
    owner_id   UUID NOT NULL REFERENCES app.users (id) ON DELETE CASCADE,
    name       TEXT NOT NULL,
    sort_order INT  NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT notebooks_name_len CHECK (char_length(name) BETWEEN 1 AND 60)
);

-- 同一用户下笔记本不重名
CREATE UNIQUE INDEX notebooks_owner_name_idx ON app.notebooks (owner_id, name);

ALTER TABLE app.notebooks ENABLE ROW LEVEL SECURITY;

CREATE POLICY notebooks_owner_isolation ON app.notebooks FOR ALL
    USING (owner_id = nullif(current_setting('app.uid', true), '')::uuid)
    WITH CHECK (owner_id = nullif(current_setting('app.uid', true), '')::uuid);

ALTER TABLE app.notes
    ADD COLUMN notebook_id UUID REFERENCES app.notebooks (id) ON DELETE SET NULL;

CREATE INDEX notes_notebook_idx ON app.notes (owner_id, notebook_id, updated_at DESC);

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'app_business') THEN
        EXECUTE 'GRANT SELECT, INSERT, UPDATE, DELETE ON app.notebooks TO app_business';
        RAISE NOTICE 'V14: granted app_business on notebooks';
    ELSE
        RAISE NOTICE 'V14: app_business 角色不存在，跳过授权';
    END IF;
END
$$;

COMMENT ON TABLE app.notebooks IS '笔记本：把笔记分层；notes.notebook_id 为空表示"未分类"';
