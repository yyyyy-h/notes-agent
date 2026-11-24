package com.notesagent.support;

import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 全测试共享的 PostgreSQL 容器（单例）。
 *
 * <p>容器初始化时会执行 {@code db/bootstrap/01-create-roles.sql}，创建三个角色。
 *
 * <p>**关键**：应用连库用的是 {@code app_business}（非超级用户），
 * Flyway 用 {@code app_migrator}。如果测试也拿超级用户连库，RLS 会被完全绕过，
 * 那样"隔离测试"就变成了自欺——这正是 {@link #registerProperties} 存在的原因，
 * 让所有测试统一走真实角色。
 */
public final class PostgresTestContainer {

    public static final PostgreSQLContainer<?> INSTANCE =
            new PostgreSQLContainer<>(DockerImageName.parse("pgvector/pgvector:pg17"))
                    .withDatabaseName("notes")
                    .withUsername("notes")
                    .withPassword("notes-dev-only")
                    // 每个 Spring 测试上下文都会建自己的连接池；上下文多了会耗尽默认的
                    // 100 个连接槽（表现为 "remaining connection slots are reserved"）。
                    .withCommand("postgres", "-c", "max_connections=300")
                    .withInitScript("db/bootstrap/01-create-roles.sql");

    static {
        INSTANCE.start();
    }

    private PostgresTestContainer() {
    }

    /** 把"业务角色连库 + 迁移角色跑 Flyway"的配置统一注册给 Spring 测试上下文。 */
    public static void registerProperties(
            org.springframework.test.context.DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", INSTANCE::getJdbcUrl);
        registry.add("spring.datasource.username", () -> "app_business");
        registry.add("spring.datasource.password", () -> "dev-only-business");
        registry.add("spring.flyway.user", () -> "app_migrator");
        registry.add("spring.flyway.password", () -> "dev-only-migrator");
        // 测试里不需要大连接池：每个上下文 2 个连接，避免互相挤占
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "2");
    }
}
