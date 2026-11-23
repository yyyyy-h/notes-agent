package com.notesagent.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import com.notesagent.support.PostgresTestContainer;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 租户上下文管道测试。
 *
 * <p>这是 D5「双层隔离」里**第一层的地基**：如果 `set_config(..., true)` 没生效，
 * 后面所有 RLS 策略都是摆设；如果用的是会话级 SET，连接池会把上一个租户带给下一个请求
 * ——那是最危险的串号事故。两条都在这里断言。
 */
@SpringBootTest
class TenantAwareJdbcTest {

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", PostgresTestContainer.INSTANCE::getJdbcUrl);
        registry.add("spring.datasource.username", PostgresTestContainer.INSTANCE::getUsername);
        registry.add("spring.datasource.password", PostgresTestContainer.INSTANCE::getPassword);
    }

    @Autowired
    private TenantAwareJdbc tenantJdbc;

    @Autowired
    private JdbcTemplate jdbc;

    private String currentSetting(JdbcTemplate template) {
        return template.queryForObject("select current_setting('app.uid', true)", String.class);
    }

    @Test
    @DisplayName("事务内能读到 app.uid")
    void settingIsVisibleInsideTransaction() {
        UUID userId = UUID.randomUUID();
        String seen = tenantJdbc.inTenant(userId, this::currentSetting);
        assertThat(seen).isEqualTo(userId.toString());
    }

    @Test
    @DisplayName("事务结束后租户 id 不残留（证明用的是事务级 set_config，而不是会话级 SET）")
    void settingIsGoneAfterTransaction() {
        UUID userId = UUID.randomUUID();
        tenantJdbc.inTenant(userId, this::currentSetting);

        // 直接在池化的连接上读：若用了会话级 SET，这里会读到上一个租户的 id。
        // 注意：PostgreSQL 的自定义 GUC 一旦在本会话设过，事务结束后会回退成**空串**而非 NULL，
        // 所以断言的是"不等于租户 id"，而不是"必须为 null"。
        String afterTransaction = currentSetting(jdbc);
        assertThat(afterTransaction)
                .as("事务结束后不得残留租户 id")
                .isNotEqualTo(userId.toString());
        assertThat(afterTransaction == null || afterTransaction.isEmpty()).isTrue();
    }

    @Test
    @DisplayName("连续两个租户不会串号")
    void twoTenantsDoNotLeak() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();

        assertThat(tenantJdbc.inTenant(first, this::currentSetting)).isEqualTo(first.toString());
        assertThat(tenantJdbc.inTenant(second, this::currentSetting)).isEqualTo(second.toString());
    }
}
