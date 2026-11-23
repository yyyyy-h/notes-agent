-- ============================================================
-- V8 · 多会话（聊天记录持久化）
-- ============================================================
-- 目标：像网页版助手那样，可以有多个对话、切换回来还能看到历史。
-- 设计取舍：
--   1. 会话存服务端（不只存浏览器），换设备也能看到；
--   2. 一个对话可以包含多个学习目标（先说线程、后说求导）；
--   3. 消息按角色存：you / agent / system / plan（路径卡也存）。

CREATE TABLE app.conversations (
    id         UUID PRIMARY KEY,
    owner_id   UUID NOT NULL REFERENCES app.users (id) ON DELETE CASCADE,
    title      TEXT NOT NULL DEFAULT '新对话',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX conversations_owner_idx ON app.conversations (owner_id, updated_at DESC);

CREATE TABLE app.conversation_messages (
    id              UUID PRIMARY KEY,
    conversation_id UUID NOT NULL REFERENCES app.conversations (id) ON DELETE CASCADE,
    owner_id        UUID NOT NULL REFERENCES app.users (id) ON DELETE CASCADE,
    role            TEXT NOT NULL,
    content         TEXT NOT NULL,
    meta            JSONB,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT conversation_messages_role_chk
        CHECK (role IN ('you', 'agent', 'system', 'plan'))
);

CREATE INDEX conversation_messages_conv_idx
    ON app.conversation_messages (conversation_id, created_at);

ALTER TABLE app.conversations ENABLE ROW LEVEL SECURITY;
ALTER TABLE app.conversation_messages ENABLE ROW LEVEL SECURITY;

CREATE POLICY conversations_owner_isolation ON app.conversations FOR ALL
    USING (owner_id = nullif(current_setting('app.uid', true), '')::uuid)
    WITH CHECK (owner_id = nullif(current_setting('app.uid', true), '')::uuid);

CREATE POLICY conversation_messages_owner_isolation ON app.conversation_messages FOR ALL
    USING (owner_id = nullif(current_setting('app.uid', true), '')::uuid)
    WITH CHECK (owner_id = nullif(current_setting('app.uid', true), '')::uuid);

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'app_business') THEN
        EXECUTE 'GRANT SELECT, INSERT, UPDATE, DELETE ON app.conversations TO app_business';
        EXECUTE 'GRANT SELECT, INSERT, UPDATE, DELETE ON app.conversation_messages TO app_business';
        RAISE NOTICE 'V8: granted app_business on conversations';
    ELSE
        RAISE NOTICE 'V8: role app_business 未创建，跳过授权';
    END IF;
END
$$;
