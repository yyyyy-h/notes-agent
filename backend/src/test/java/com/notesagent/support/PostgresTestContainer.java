package com.notesagent.support;

import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 全测试共享的 PostgreSQL 容器（单例）。
 *
 * <p>为什么用单例而不用 {@code @Container}：
 * 多个测试类各自起一个容器会让一次 {@code mvn verify} 多花十几秒；
 * 这里让整个 JVM 复用一个容器，生命周期由 Testcontainers 的 Ryuk 在退出时回收。
 */
public final class PostgresTestContainer {

    public static final PostgreSQLContainer<?> INSTANCE =
            new PostgreSQLContainer<>(DockerImageName.parse("postgres:17-alpine"))
                    .withDatabaseName("notes")
                    .withUsername("notes")
                    .withPassword("notes-dev-only")
                    .withInitScript("db/bootstrap/01-create-roles.sql");

    static {
        INSTANCE.start();
    }

    private PostgresTestContainer() {
    }
}
