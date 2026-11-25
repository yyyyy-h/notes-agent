-- ============================================================
-- V16 · 笔记向量（RAG 的检索底座）
-- ============================================================
-- 用途：讲某个概念时，从"你自己的笔记"里召回相关内容作为材料。
--
-- 为什么一条笔记一个向量（不分块）：
--   · 个人笔记通常几百字，整篇就是"一个意思"，分块反而切碎语义；
--   · 真要分块，`text_hash` 这类字段以后再加，不破坏现有数据。
--
-- 维度固定 1024（bge-m3），和 term_embeddings 保持一致；换模型请新建表。

CREATE TABLE app.note_embeddings (
    note_id    UUID PRIMARY KEY REFERENCES app.notes (id) ON DELETE CASCADE,
    owner_id   UUID NOT NULL REFERENCES app.users (id) ON DELETE CASCADE,
    model      TEXT NOT NULL,
    dim        INT  NOT NULL,
    embedding  vector(1024) NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX note_embeddings_owner_idx ON app.note_embeddings (owner_id);

CREATE INDEX note_embeddings_hnsw_idx
    ON app.note_embeddings USING hnsw (embedding vector_cosine_ops);

ALTER TABLE app.note_embeddings ENABLE ROW LEVEL SECURITY;

CREATE POLICY note_embeddings_owner_isolation ON app.note_embeddings FOR ALL
    USING (owner_id = nullif(current_setting('app.uid', true), '')::uuid)
    WITH CHECK (owner_id = nullif(current_setting('app.uid', true), '')::uuid);

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'app_business') THEN
        EXECUTE 'GRANT SELECT, INSERT, UPDATE, DELETE ON app.note_embeddings TO app_business';
        RAISE NOTICE 'V16: granted app_business on note_embeddings';
    ELSE
        RAISE NOTICE 'V16: app_business 角色不存在，跳过授权';
    END IF;
END
$$;

COMMENT ON TABLE app.note_embeddings IS '笔记向量：讲解时从自己的笔记里召回相关材料（RAG）';
