-- ============================================================
-- V12 · 笔记草稿与"采用入图谱"
-- ============================================================
-- 分工（R37）：
--   Agent 写草稿（status=draft）→ 只有用户点「采用」才转正并入图谱
--   转正时把草稿里抽出的概念/关系一次性写入（用户已经看过并同意）
--
-- 为什么把抽取结果存在 notes.extraction 里：
--   采用时不需要再调一次模型；同时"当初 Agent 提议了什么"可追溯。

ALTER TABLE app.notes ADD COLUMN status TEXT NOT NULL DEFAULT 'active';
ALTER TABLE app.notes ADD COLUMN source TEXT NOT NULL DEFAULT 'user';
ALTER TABLE app.notes ADD COLUMN term_id UUID REFERENCES app.terms (id) ON DELETE SET NULL;
ALTER TABLE app.notes ADD COLUMN extraction JSONB;
ALTER TABLE app.notes ADD COLUMN provenance JSONB;

ALTER TABLE app.notes
    ADD CONSTRAINT notes_status_chk CHECK (status IN ('draft', 'active'));
ALTER TABLE app.notes
    ADD CONSTRAINT notes_source_chk CHECK (source IN ('user', 'agent'));

CREATE INDEX notes_owner_status_idx ON app.notes (owner_id, status, updated_at DESC);

COMMENT ON COLUMN app.notes.status IS 'draft=Agent 草稿（不进检索语料）；active=正式笔记';
COMMENT ON COLUMN app.notes.extraction IS '草稿抽出的概念与关系：{concepts:[], relations:[]}';
COMMENT ON COLUMN app.notes.provenance IS '溯源：{request_id, prompt_version, model}';
