-- ============================================================
-- V15 · 笔记正文格式（富文本）
-- ============================================================
-- 为什么要记格式：
--   · 历史笔记和 Agent 生成的笔记是 markdown；
--   · 手写笔记改用富文本编辑器后是 HTML；
--   · 两种都要能显示，不能一改就乱。
--
-- 默认 markdown，历史数据不用迁移；只有用富文本编辑器保存时才写 html。

ALTER TABLE app.notes ADD COLUMN body_format TEXT NOT NULL DEFAULT 'markdown';

ALTER TABLE app.notes
    ADD CONSTRAINT notes_body_format_chk CHECK (body_format IN ('markdown', 'html'));

COMMENT ON COLUMN app.notes.body_format IS 'markdown=纯文本/Markdown；html=富文本编辑器保存的 HTML';
