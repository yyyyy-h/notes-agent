-- ============================================================
-- V9 · 对话级学习状态（切回对话能接着学）
-- ============================================================
-- 问题：切走再切回来，当前学习会话与"待确认的复述"丢了，
-- 于是界面上的「自认掌握 / 回会了」按钮消失，用户被卡住。
-- 做法：把"当前学习会话"和"最后一次复述"挂在对话上，切回即恢复。

ALTER TABLE app.conversations
    ADD COLUMN current_session_id UUID REFERENCES app.study_sessions (id) ON DELETE SET NULL;

ALTER TABLE app.conversations
    ADD COLUMN last_recitation_id UUID REFERENCES app.recitations (id) ON DELETE SET NULL;

COMMENT ON COLUMN app.conversations.current_session_id IS '该对话当前的学习会话（切回对话时据此恢复进度）';
COMMENT ON COLUMN app.conversations.last_recitation_id IS '最近一次复述（judging 状态下确认掌握需要它）';
