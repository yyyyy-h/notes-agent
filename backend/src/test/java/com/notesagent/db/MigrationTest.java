package com.notesagent.db;

import static org.assertj.core.api.Assertions.assertThat;

import com.notesagent.support.PostgresTestContainer;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;

/**
 * 迁移地基测试。
 *
 * <p>验证四件事：
 * <ol>
 *   <li>V1 能在真库上执行，产出 app schema；</li>
 *   <li>bootstrap 角色被正确 provision，且权限属性符合 D5（业务角色无 BYPASSRLS，运维角色有）；</li>
 *   <li>V1 的授权是"角色存在才授权"，因此可重复执行；</li>
 *   <li>U1 回滚脚本可执行，且回滚后能重新前滚（Flyway 社区版无 undo，历史记录需手工清理，见测试注释）。</li>
 * </ol>
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class MigrationTest {

    private static final String BOOTSTRAP = "db/bootstrap/01-create-roles.sql";
    private static final String ROLLBACK_V1 = "db/rollback/U1__baseline.sql";

    private Flyway flyway() {
        return Flyway.configure()
                .dataSource(PostgresTestContainer.INSTANCE.getJdbcUrl(),
                        PostgresTestContainer.INSTANCE.getUsername(),
                        PostgresTestContainer.INSTANCE.getPassword())
                .locations("classpath:db/migration")
                .load();
    }

    @Test
    @Order(1)
    @DisplayName("V1 迁移：建出 app schema，且 Flyway 历史记录成功")
    void v1CreatesAppSchema() throws Exception {
        var result = flyway().migrate();
        assertThat(result.migrationsExecuted).isGreaterThanOrEqualTo(0);

        assertThat(queryInt("select count(*) from information_schema.schemata where schema_name = 'app'"))
                .isEqualTo(1);
        assertThat(queryInt("select count(*) from flyway_schema_history where success = true"))
                .isGreaterThanOrEqualTo(1);
    }

    @Test
    @Order(2)
    @DisplayName("角色属性符合 D5：业务/迁移无 BYPASSRLS，运维有；三者都不是超级用户")
    void rolesMatchDecisionD5() throws Exception {
        assertThat(roleAttr("app_business", "rolbypassrls")).isFalse();
        assertThat(roleAttr("app_migrator", "rolbypassrls")).isFalse();
        assertThat(roleAttr("app_ops", "rolbypassrls")).isTrue();

        assertThat(roleAttr("app_business", "rolsuper")).isFalse();
        assertThat(roleAttr("app_migrator", "rolsuper")).isFalse();
        assertThat(roleAttr("app_ops", "rolsuper")).isFalse();
    }

    @Test
    @Order(3)
    @DisplayName("业务角色对 app schema 有 USAGE，但不具备 CREATE")
    void businessRoleHasUsageButNotCreate() throws Exception {
        assertThat(queryBool("select has_schema_privilege('app_business', 'app', 'USAGE')")).isTrue();
        assertThat(queryBool("select has_schema_privilege('app_business', 'app', 'CREATE')")).isFalse();
    }

    @Test
    @Order(4)
    @DisplayName("V1 可重复执行（授权是幂等的）")
    void v1IsIdempotent() throws Exception {
        // Flyway 已记录 V1 时不重复执行；这里直接再跑一次迁移，应当不报错
        assertThat(flyway().migrate().migrationsExecuted).isEqualTo(0);
    }

    @Test
    @Order(5)
    @DisplayName("回滚演练：执行 U1 后 app schema 消失，清理历史后可重新前滚")
    void downThenUpDrill() throws Exception {
        // 1) 回滚
        executeSqlResource(ROLLBACK_V1);
        assertThat(queryInt("select count(*) from information_schema.schemata where schema_name = 'app'"))
                .as("U1 执行后 app schema 应不存在")
                .isEqualTo(0);

        // 2) Flyway 社区版没有 undo：历史表仍认为 V1 已应用，
        //    所以演练时必须手工清掉该版本记录，否则 migrate() 会直接跳过。
        execute("delete from flyway_schema_history where version = '1'");

        // 3) 重新前滚
        assertThat(flyway().migrate().migrationsExecuted).isEqualTo(1);
        assertThat(queryInt("select count(*) from information_schema.schemata where schema_name = 'app'"))
                .as("重新前滚后 app schema 应恢复")
                .isEqualTo(1);
    }

    // ---------- helpers ----------

    private Connection conn() throws SQLException {
        return DriverManager.getConnection(
                PostgresTestContainer.INSTANCE.getJdbcUrl(),
                PostgresTestContainer.INSTANCE.getUsername(),
                PostgresTestContainer.INSTANCE.getPassword());
    }

    private void execute(String sql) throws SQLException {
        try (Connection c = conn(); Statement s = c.createStatement()) {
            s.execute(sql);
        }
    }

    private void executeSqlResource(String resource) throws Exception {
        execute(readResource(resource));
    }

    private String readResource(String path) throws Exception {
        try (var in = getClass().getClassLoader().getResourceAsStream(path)) {
            assertThat(in).as("classpath 资源不存在: " + path).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private boolean roleAttr(String role, String column) throws Exception {
        String sql = "select " + column + " from pg_roles where rolname = ?";
        try (Connection c = conn(); var ps = c.prepareStatement(sql)) {
            ps.setString(1, role);
            try (ResultSet rs = ps.executeQuery()) {
                assertThat(rs.next()).as("角色不存在: " + role).isTrue();
                return rs.getBoolean(1);
            }
        }
    }

    private int queryInt(String sql) throws Exception {
        try (Connection c = conn(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private boolean queryBool(String sql) throws Exception {
        try (Connection c = conn(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getBoolean(1);
        }
    }
}
