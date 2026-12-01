package com.notesagent.support;

import java.nio.file.Files;
import java.nio.file.Path;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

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

    static final org.testcontainers.containers.Network NETWORK = org.testcontainers.containers.Network.newNetwork();
    static final String WORKFLOW_PASSWORD = "workflow-test-runtime";
    public static final PostgreSQLContainer<?> INSTANCE =
            new PostgreSQLContainer<>(DockerImageName.parse("pgvector/pgvector:pg17"))
                    .withDatabaseName("notes")
                    .withUsername("notes")
                    .withPassword("notes-dev-only")
                    .withNetwork(NETWORK)
                    .withNetworkAliases("workflow-db")
                    // 每个 Spring 测试上下文都会建自己的连接池；上下文多了会耗尽默认的
                    // 100 个连接槽（表现为 "remaining connection slots are reserved"）。
                    .withCommand("postgres", "-c", "max_connections=300")
                    .withInitScript("db/bootstrap/01-create-roles.sql");

    static {
        INSTANCE.start();
        INSTANCE.copyFileToContainer(MountableFile.forHostPath(repositoryRoot().resolve(
                "agent-service/db/provision.sql")), "/tmp/workflow-provision.sql");
        try {
            var result = INSTANCE.execInContainer("env", "TEACHING_DB_PASSWORD=" + WORKFLOW_PASSWORD,
                    "psql", "-U", INSTANCE.getUsername(), "-d", INSTANCE.getDatabaseName(),
                    "-f", "/tmp/workflow-provision.sql");
            if (result.getExitCode() != 0) throw new IllegalStateException("Workflow test provisioning failed");
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Workflow test provisioning failed", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Workflow test provisioning interrupted", e);
        }
    }

    static Path repositoryRoot() {
        Path working = Path.of("").toAbsolutePath();
        return Files.isDirectory(working.resolve("agent-service")) ? working : working.resolve("..").normalize();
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
