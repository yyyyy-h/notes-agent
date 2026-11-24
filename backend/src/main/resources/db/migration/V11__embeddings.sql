-- ============================================================
-- V11 · 术语向量（pgvector）
-- ============================================================
-- 用途（分用途、分阈值，见台账 R34）：
--   1. 同语言变体查重：幂等 / 幂等性 / 幂等操作 → 只提示，不自动合并
--   2. 笔记检索召回（后续 RAG 的底座）
--
-- 注意：
--   · 跨语言（幂等 vs idempotency）实测相似度只有 0.40，和无关词 0.46 区分不开
--     → 跨语言别名**不依赖**向量，仍走"模型提议 + 用户确认"
--   · 扩展必须在超级用户下建（bootstrap 脚本里做），这里只建表
--   · 维度固定 1024（bge-m3）。换模型时新增列或新表，不要原地改维度

CREATE TABLE app.term_embeddings (
    term_id    UUID PRIMARY KEY REFERENCES app.terms (id) ON DELETE CASCADE,
    owner_id   UUID NOT NULL REFERENCES app.users (id) ON DELETE CASCADE,
    model      TEXT NOT NULL,
    dim        INT  NOT NULL,
    embedding  vector(1024) NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX term_embeddings_owner_idx ON app.term_embeddings (owner_id);

-- 余弦距离的近似最近邻索引（pgvector >= 0.5 支持 HNSW）
CREATE INDEX term_embeddings_hnsw_idx
    ON app.term_embeddings USING hnsw (embedding vector_cosine_ops);

ALTER TABLE app.term_embeddings ENABLE ROW LEVEL SECURITY;

CREATE POLICY term_embeddings_owner_isolation ON app.term_embeddings FOR ALL
    USING (owner_id = nullif(current_setting('app.uid', true), '')::uuid)
    WITH CHECK (owner_id = nullif(current_setting('app.uid', true), '')::uuid);

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'app_business') THEN
        EXECUTE 'GRANT SELECT, INSERT, UPDATE, DELETE ON app.term_embeddings TO app_business';
        RAISE NOTICE 'V11: granted app_business on term_embeddings';
    ELSE
        RAISE NOTICE 'V11: role app_business 未创建，跳过授权';
    END IF;
END
$$;
