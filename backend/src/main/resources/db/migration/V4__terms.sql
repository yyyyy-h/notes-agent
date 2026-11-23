-- ============================================================
-- V4 · 术语节点 / 名称（规范名+别名）/ 边类型 / 边 / 待解释队列
-- ============================================================
-- 这是学习机制的数据地基。两条设计要点：
--   1. **规范名与别名同表**（term_names）：这样"别名不能撞别人规范名"用一条唯一索引就解决了，
--      拆成两张表就要跨表约束，早晚出事（1B §1.3）。
--   2. 本切片**只开放计划层（plan）边**：知识层边要求两端已确认，而确认流程在切片 3。
--      现在建一条"两端未确认的知识边"是无法被验证的，所以不开放。
--
-- 全部业务表启用 RLS（M56 的例外只针对 users/auth_sessions）。

-- ---------- 边类型：封闭枚举（系统参考数据，无 owner_id） ----------
CREATE TABLE app.edge_types (
    code             TEXT PRIMARY KEY,
    display          TEXT    NOT NULL,
    allow_plan       BOOLEAN NOT NULL DEFAULT false,
    allow_knowledge  BOOLEAN NOT NULL DEFAULT false,
    sort_order       INT     NOT NULL DEFAULT 0
);

COMMENT ON TABLE app.edge_types IS '边类型封闭枚举（M23 批准的 8 个）。系统参考数据，不属用户数据';

INSERT INTO app.edge_types (code, display, allow_plan, allow_knowledge, sort_order) VALUES
    ('prerequisite',  '前提',   true,  true,  1),
    ('part_of',       '属于',   true,  true,  2),
    ('derived_from',  '由…推出', true,  true,  3),
    ('used_for',      '用于',   false, true,  4),
    ('contrast',      '对比',   false, true,  5),
    ('causes',        '导致',   false, true,  6),
    ('instance_of',   '实例',   false, true,  7),
    ('equivalent_to', '等价',   false, true,  8);

-- ---------- 术语节点 ----------
CREATE TABLE app.terms (
    id                UUID PRIMARY KEY,
    owner_id          UUID        NOT NULL REFERENCES app.users (id) ON DELETE CASCADE,
    definition        TEXT,
    status            TEXT        NOT NULL DEFAULT 'unknown',
    status_changed_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    explained_at      TIMESTAMPTZ,
    confirmed_at      TIMESTAMPTZ,
    parked_reason     TEXT,
    archived_at       TIMESTAMPTZ,
    version           INT         NOT NULL DEFAULT 0,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT terms_status_chk CHECK (status IN (
        'unknown', 'declared_known', 'queued', 'explained', 'judging', 'confirmed', 'blocked', 'parked')),
    CONSTRAINT terms_parked_reason_chk CHECK (status <> 'parked' OR parked_reason IS NOT NULL)
);

COMMENT ON COLUMN app.terms.status IS '未知/自评已会/待解释/已解释/判定中/已确认/判定阻塞/已挂起（图3 七态 + declared_known）';

CREATE INDEX terms_owner_status_idx ON app.terms (owner_id, status)
    WHERE archived_at IS NULL;

-- ---------- 名称：规范名 + 别名共用一张表 ----------
CREATE TABLE app.term_names (
    id                 UUID PRIMARY KEY,
    owner_id           UUID NOT NULL REFERENCES app.users (id) ON DELETE CASCADE,
    term_id            UUID NOT NULL REFERENCES app.terms (id) ON DELETE CASCADE,
    name_key           TEXT NOT NULL,
    display            TEXT NOT NULL,
    kind               TEXT NOT NULL,
    normalizer_version INT  NOT NULL,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT term_names_kind_chk CHECK (kind IN ('canonical', 'alias')),
    CONSTRAINT term_names_key_len CHECK (char_length(name_key) BETWEEN 1 AND 200),
    -- 同一用户内，任何名字（规范名或别名）唯一
    CONSTRAINT term_names_key_unique UNIQUE (owner_id, name_key)
);

-- 一个术语只有一个规范名
CREATE UNIQUE INDEX term_names_one_canonical_idx
    ON app.term_names (term_id) WHERE kind = 'canonical';

CREATE INDEX term_names_term_idx ON app.term_names (term_id);

-- ---------- 边 ----------
CREATE TABLE app.edges (
    id                    UUID PRIMARY KEY,
    owner_id              UUID NOT NULL REFERENCES app.users (id) ON DELETE CASCADE,
    layer                 TEXT NOT NULL,
    type_code             TEXT NOT NULL REFERENCES app.edge_types (code),
    from_term_id          UUID NOT NULL REFERENCES app.terms (id) ON DELETE CASCADE,
    to_term_id            UUID NOT NULL REFERENCES app.terms (id) ON DELETE CASCADE,
    status                TEXT NOT NULL DEFAULT 'active',
    created_by            TEXT NOT NULL DEFAULT 'user',
    promoted_from_edge_id UUID REFERENCES app.edges (id) ON DELETE SET NULL,
    promoted_at           TIMESTAMPTZ,
    created_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT edges_layer_chk CHECK (layer IN ('plan', 'knowledge')),
    CONSTRAINT edges_status_chk CHECK (status IN ('proposed', 'active', 'rejected')),
    CONSTRAINT edges_created_by_chk CHECK (created_by IN ('user', 'agent')),
    CONSTRAINT edges_no_self_loop CHECK (from_term_id <> to_term_id)
);

COMMENT ON TABLE app.edges IS '边：plan 层=教学计划依赖；knowledge 层=已确认知识关系（本切片未开放）';

CREATE UNIQUE INDEX edges_active_unique_idx
    ON app.edges (owner_id, layer, type_code, from_term_id, to_term_id)
    WHERE status = 'active';

CREATE INDEX edges_owner_layer_idx ON app.edges (owner_id, layer);

-- ---------- 待解释队列 ----------
-- 说明：1B 设计里队列按会话；但会话表在切片 3 才出现。
-- 本切片先做**用户级队列**（"我还没解释的术语"），等会话落地时再加 session_id。
CREATE TABLE app.term_queue (
    id          UUID PRIMARY KEY,
    owner_id    UUID NOT NULL REFERENCES app.users (id) ON DELETE CASCADE,
    term_id     UUID NOT NULL REFERENCES app.terms (id) ON DELETE CASCADE,
    position    BIGINT NOT NULL,
    enqueued_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    popped_at   TIMESTAMPTZ
);

-- 同一个术语不能同时排两次队（已出队的可以重新入队）
CREATE UNIQUE INDEX term_queue_open_unique_idx
    ON app.term_queue (owner_id, term_id) WHERE popped_at IS NULL;

CREATE INDEX term_queue_order_idx ON app.term_queue (owner_id, position)
    WHERE popped_at IS NULL;

-- ---------- RLS ----------
ALTER TABLE app.terms      ENABLE ROW LEVEL SECURITY;
ALTER TABLE app.term_names ENABLE ROW LEVEL SECURITY;
ALTER TABLE app.edges      ENABLE ROW LEVEL SECURITY;
ALTER TABLE app.term_queue ENABLE ROW LEVEL SECURITY;

CREATE POLICY terms_owner_isolation ON app.terms FOR ALL
    USING (owner_id = nullif(current_setting('app.uid', true), '')::uuid)
    WITH CHECK (owner_id = nullif(current_setting('app.uid', true), '')::uuid);

CREATE POLICY term_names_owner_isolation ON app.term_names FOR ALL
    USING (owner_id = nullif(current_setting('app.uid', true), '')::uuid)
    WITH CHECK (owner_id = nullif(current_setting('app.uid', true), '')::uuid);

CREATE POLICY edges_owner_isolation ON app.edges FOR ALL
    USING (owner_id = nullif(current_setting('app.uid', true), '')::uuid)
    WITH CHECK (owner_id = nullif(current_setting('app.uid', true), '')::uuid);

CREATE POLICY term_queue_owner_isolation ON app.term_queue FOR ALL
    USING (owner_id = nullif(current_setting('app.uid', true), '')::uuid)
    WITH CHECK (owner_id = nullif(current_setting('app.uid', true), '')::uuid);

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'app_business') THEN
        EXECUTE 'GRANT SELECT ON app.edge_types TO app_business';
        EXECUTE 'GRANT SELECT, INSERT, UPDATE, DELETE ON app.terms TO app_business';
        EXECUTE 'GRANT SELECT, INSERT, UPDATE, DELETE ON app.term_names TO app_business';
        EXECUTE 'GRANT SELECT, INSERT, UPDATE, DELETE ON app.edges TO app_business';
        EXECUTE 'GRANT SELECT, INSERT, UPDATE, DELETE ON app.term_queue TO app_business';
        RAISE NOTICE 'V4: granted app_business on term tables';
    ELSE
        RAISE NOTICE 'V4: role app_business 未创建，跳过授权';
    END IF;
END
$$;
