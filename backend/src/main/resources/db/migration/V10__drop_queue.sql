-- ============================================================
-- V10 · 队列合并为派生视图（R32）
-- ============================================================
-- 背景：term_queue 与 terms.status='queued' 是同一件事的两份真相；
-- 而且 position / popped_at 从来没人读（教学顺序由计划图拓扑排序决定）。
-- 决定：删表，队列改为"status='queued' 的术语"这一派生视图。
--
-- 数据影响：队列本身不丢——凡是 queued 的术语仍在 terms 表里；
-- 仅丢失 position 与 popped_at 两个从未被使用的字段。

DROP TABLE IF EXISTS app.term_queue;

COMMENT ON COLUMN app.terms.status IS
    '术语状态。status=''queued'' 即"待解释"，等价于旧 term_queue 的语义（V10 起）';
