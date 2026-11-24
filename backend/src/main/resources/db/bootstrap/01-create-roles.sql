-- ============================================================
-- 集群级 bootstrap：创建三个数据库角色（D5 派生）
-- ============================================================
-- 为什么不在 Flyway 迁移里做：Flyway 迁移是"库内 schema 演进"，
-- 而角色是**集群级**对象、需要 CREATEROLE/超级用户权限，属于 provision 范畴。
--
-- 三个角色的职责边界：
--   app_migrator : 只做 DDL（Flyway 用），不出现于请求路径
--   app_business : 受 RLS 约束，**唯一允许**出现在请求路径上的角色
--   app_ops      : 具备 BYPASSRLS，仅备份/运维用，**严禁**被业务代码引用
--
-- ⚠️ 下面的密码是**本地开发占位值**，仅用于 docker-compose / Testcontainers。
--    生产环境必须另行 provision，并用密钥管理注入真实口令。绝不可直接使用。
--
-- ⚠️ 关键前提：应用**必须**以 app_business 连库。若以超级用户（如 notes）连接，
--    RLS 会被完全绕过——那正是"看起来有隔离、其实没有"的经典事故。

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'app_migrator') THEN
        EXECUTE 'CREATE ROLE app_migrator LOGIN PASSWORD ''dev-only-migrator'' NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS';
        RAISE NOTICE 'bootstrap: created app_migrator';
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'app_business') THEN
        EXECUTE 'CREATE ROLE app_business LOGIN PASSWORD ''dev-only-business'' NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS';
        RAISE NOTICE 'bootstrap: created app_business';
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'app_ops') THEN
        EXECUTE 'CREATE ROLE app_ops LOGIN PASSWORD ''dev-only-ops'' NOSUPERUSER NOCREATEDB NOCREATEROLE BYPASSRLS';
        RAISE NOTICE 'bootstrap: created app_ops';
    END IF;

    -- app_migrator 需要：建 schema（V1）+ 在 public 放 Flyway 历史表
    EXECUTE format('GRANT CREATE ON DATABASE %I TO app_migrator', current_database());
    EXECUTE 'GRANT CREATE, USAGE ON SCHEMA public TO app_migrator';

    -- app_business 需要能连上并使用 public（Flyway 历史表它不读，但 PG 会做名称解析）
    EXECUTE 'GRANT USAGE ON SCHEMA public TO app_business';
    RAISE NOTICE 'bootstrap: grants applied';
END
$$;

-- ------------------------------------------------------------
-- 向量扩展（pgvector）。init 脚本以超级用户执行，而 Flyway 用 app_migrator（非超级用户），
-- 扩展只能在这里建。注意：init 脚本只在**空数据卷**时执行；
-- 已有数据库需手动 `CREATE EXTENSION IF NOT EXISTS vector;` 一次。
-- ------------------------------------------------------------
CREATE EXTENSION IF NOT EXISTS vector;
