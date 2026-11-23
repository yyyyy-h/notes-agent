-- ============================================================
-- V2 · 认证基础：users + auth_sessions
-- ============================================================
-- 为什么这两张表**不启用 RLS**（这是 D5 的显式例外，需在文档中登记）：
--   认证发生在"租户已知"之前——登录要用用户名找用户、校验会话要用 token 哈希找会话，
--   此时根本不知道 app.uid。若对它们启用 RLS，登录本身就无法完成。
--   因此：
--     · 这两张表只由 AuthService 访问，查询条件写死（username / token_hash），
--       不做任何"按用户列举"的查询；
--     · 从切片 1 起的**业务表**（notes 等）一律启用 RLS（双层隔离真正生效的地方）。
--
-- 时间戳策略：created_at/updated_at 用数据库默认值；业务时间（expires_at）由应用注入。

CREATE TABLE app.users (
    id                  UUID PRIMARY KEY,
    username            TEXT        NOT NULL,
    password_hash       TEXT        NOT NULL,
    status              TEXT        NOT NULL DEFAULT 'active',
    password_changed_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT users_username_key UNIQUE (username),
    CONSTRAINT users_username_len CHECK (char_length(username) BETWEEN 3 AND 64),
    CONSTRAINT users_status_chk CHECK (status IN ('active', 'disabled'))
);

COMMENT ON TABLE app.users IS '账号表。关闭注册（D9），只能经管理入口创建';

CREATE TABLE app.auth_sessions (
    id          UUID PRIMARY KEY,
    user_id     UUID        NOT NULL REFERENCES app.users (id) ON DELETE CASCADE,
    token_hash  TEXT        NOT NULL,
    issued_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at  TIMESTAMPTZ NOT NULL,
    revoked_at  TIMESTAMPTZ,
    user_agent  TEXT,
    CONSTRAINT auth_sessions_token_key UNIQUE (token_hash)
);

COMMENT ON COLUMN app.auth_sessions.token_hash IS '只存 token 的 SHA-256，绝不存明文';

CREATE INDEX auth_sessions_user_idx ON app.auth_sessions (user_id);
CREATE INDEX auth_sessions_expires_idx ON app.auth_sessions (expires_at);

-- 与 V1 相同的"角色存在则授权"策略
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'app_business') THEN
        EXECUTE 'GRANT SELECT, INSERT, UPDATE, DELETE ON app.users TO app_business';
        EXECUTE 'GRANT SELECT, INSERT, UPDATE, DELETE ON app.auth_sessions TO app_business';
        RAISE NOTICE 'V2: granted app_business on users/auth_sessions';
    ELSE
        RAISE NOTICE 'V2: role app_business 未创建，跳过授权';
    END IF;
END
$$;
