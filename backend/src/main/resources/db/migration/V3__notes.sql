-- ============================================================
-- V3 · 笔记表 + 第一条真正的 RLS 策略
-- ============================================================
-- 这是 D5「双层隔离」第一次真正生效：
--   第 1 层：应用层每条 SQL 都带 owner_id 条件（见 NoteRepository）
--   第 2 层：数据库 RLS 策略（本文件）
-- 只有两层都在，才叫"双层"。
--
-- 重要细节：策略里用了 nullif(..., '')，原因：
--   PostgreSQL 的自定义 GUC 一旦在某会话里被设置过，事务结束后会回退成**空串**而不是 NULL；
--   若直接 ''::uuid 会抛 "invalid input syntax for type uuid"。
--   nullif 把它转成 NULL → 策略为假 → 返回 0 行（fail-closed），而不是报错。

CREATE TABLE app.notes (
    id         UUID PRIMARY KEY,
    owner_id   UUID        NOT NULL REFERENCES app.users (id) ON DELETE CASCADE,
    title      TEXT        NOT NULL,
    body       TEXT        NOT NULL DEFAULT '',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at TIMESTAMPTZ,
    CONSTRAINT notes_title_len CHECK (char_length(title) BETWEEN 1 AND 200),
    CONSTRAINT notes_body_len CHECK (char_length(body) <= 100000)
);

COMMENT ON TABLE app.notes IS '笔记。启用 RLS：每行只能被其 owner 看见';

CREATE INDEX notes_owner_updated_idx ON app.notes (owner_id, updated_at DESC)
    WHERE deleted_at IS NULL;

ALTER TABLE app.notes ENABLE ROW LEVEL SECURITY;

CREATE POLICY notes_owner_isolation ON app.notes
    FOR ALL
    USING (owner_id = nullif(current_setting('app.uid', true), '')::uuid)
    WITH CHECK (owner_id = nullif(current_setting('app.uid', true), '')::uuid);

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'app_business') THEN
        EXECUTE 'GRANT SELECT, INSERT, UPDATE, DELETE ON app.notes TO app_business';
        RAISE NOTICE 'V3: granted app_business on notes';
    ELSE
        RAISE NOTICE 'V3: role app_business 未创建，跳过授权';
    END IF;
END
$$;
