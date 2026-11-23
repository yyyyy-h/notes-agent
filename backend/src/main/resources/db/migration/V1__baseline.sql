-- ============================================================
-- V1 · baseline：只建 schema 与权限，**不建任何业务表**
-- ============================================================
-- 设计要点：
--   1. 业务对象统一放 app schema，public 只留给扩展与工具。
--   2. 角色由 bootstrap 脚本 provision（集群级），本迁移只做"若存在则授权"，
--      因此本迁移在"角色未 provision"的库上也能成功执行（本地裸跑友好）。
--   3. 不在这里建表：业务表按切片分批迁移（M24）。

CREATE SCHEMA IF NOT EXISTS app;

COMMENT ON SCHEMA app IS '业务 schema：节点/边/队列/会话/证据等业务表都在这里；public 仅放扩展与工具';

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'app_business') THEN
        EXECUTE 'GRANT USAGE ON SCHEMA app TO app_business';
        EXECUTE 'GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA app TO app_business';
        EXECUTE 'GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA app TO app_business';
        EXECUTE 'ALTER DEFAULT PRIVILEGES IN SCHEMA app GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO app_business';
        EXECUTE 'ALTER DEFAULT PRIVILEGES IN SCHEMA app GRANT USAGE, SELECT ON SEQUENCES TO app_business';
        RAISE NOTICE 'V1: granted app_business on schema app';
    ELSE
        RAISE NOTICE 'V1: role app_business 未创建，跳过授权（跑 bootstrap/01-create-roles.sql 后重跑迁移）';
    END IF;

    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'app_migrator') THEN
        EXECUTE 'GRANT USAGE, CREATE ON SCHEMA app TO app_migrator';
        RAISE NOTICE 'V1: granted app_migrator on schema app';
    ELSE
        RAISE NOTICE 'V1: role app_migrator 未创建，跳过授权';
    END IF;
END
$$;
