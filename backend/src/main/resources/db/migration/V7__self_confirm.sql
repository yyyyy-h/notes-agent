-- ============================================================
-- V7 · 自认掌握（用户否决权）
-- ============================================================
-- 产品决定（R27）：判定不通过时，用户仍可自认掌握。
-- 但证据必须诚实：confirmed_by 区分"判定通过后确认"与"用户自认"，
-- 界面与后续统计都能看出差别，绝不伪装成"判定通过"。

ALTER TABLE app.terms
    ADD COLUMN confirmed_by TEXT;

ALTER TABLE app.terms
    ADD CONSTRAINT terms_confirmed_by_chk
        CHECK (confirmed_by IS NULL OR confirmed_by IN ('judgement', 'self'));

COMMENT ON COLUMN app.terms.confirmed_by IS
    '掌握依据：judgement=判定通过后用户确认；self=用户自认（无判定证据）';
