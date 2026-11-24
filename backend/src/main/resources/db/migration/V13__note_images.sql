-- ============================================================
-- V13 · 笔记图片（手写笔记贴图）
-- ============================================================
-- 为什么存数据库而不是文件系统：
--   · 单机部署没有对象存储，文件系统和库要一起备份，容易漏；
--   · 图片和笔记同属一个租户，放一张表里可以直接受 RLS 保护；
--   · 体积有上限（5MB/张），bytea 完全扛得住，不需要 TOAST 调优。
--
-- 访问方式：GET /api/notes/images/{id}，**必须带 Bearer**。
-- 前端用 fetch + objectURL 渲染，不把 token 放进 URL（避免日志/历史泄露）。

CREATE TABLE app.note_images (
    id         UUID PRIMARY KEY,
    owner_id   UUID NOT NULL REFERENCES app.users (id) ON DELETE CASCADE,
    mime       TEXT NOT NULL,
    bytes      BYTEA NOT NULL,
    byte_size  INT  NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT note_images_mime_chk
        CHECK (mime IN ('image/png', 'image/jpeg', 'image/gif', 'image/webp')),
    CONSTRAINT note_images_size_chk CHECK (byte_size BETWEEN 1 AND 5242880)
);

CREATE INDEX note_images_owner_idx ON app.note_images (owner_id, created_at DESC);

ALTER TABLE app.note_images ENABLE ROW LEVEL SECURITY;

CREATE POLICY note_images_owner_isolation ON app.note_images FOR ALL
    USING (owner_id = nullif(current_setting('app.uid', true), '')::uuid)
    WITH CHECK (owner_id = nullif(current_setting('app.uid', true), '')::uuid);

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'app_business') THEN
        EXECUTE 'GRANT SELECT, INSERT, UPDATE, DELETE ON app.note_images TO app_business';
        RAISE NOTICE 'V13: granted app_business on note_images';
    ELSE
        RAISE NOTICE 'V13: app_business 角色不存在，跳过授权';
    END IF;
END
$$;

COMMENT ON TABLE app.note_images IS '手写笔记里粘贴的图片；单张 ≤5MB，仅 png/jpeg/gif/webp';
