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
import org.junit.jupiter.api.BeforeAll;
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
 *   <li>bootstrap 角色被正确 provision，权限属性符合 D5；</li>
 *   <li>V1 的授权是"角色存在才授权"，因此可重复执行；</li>
 *   <li>U1 回滚脚本可执行，且回滚后能重新前滚。</li>
 * </ol>
 *
 * <p><b>为什么单独建一个 database</b>：回滚演练会 `DROP SCHEMA app CASCADE` 并删迁移历史，
 * 这会破坏其他测试类的共享库状态（曾经真的把后面的 Spring 上下文搞挂）。
 * 演练放到独立的 `migration_drill` 库，共享库保持干净。
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class MigrationTest {

    private static final String DRILL_DB = "migration_drill";
    private static final String BOOTSTRAP = "db/bootstrap/01-create-roles.sql";
    private static final String ROLLBACK_V1 = "db/rollback/U1__baseline.sql";

    private static String drillUrl;

    @BeforeAll
    static void prepareDrillDatabase() throws Exception {
        try (Connection c = baseConnection(); Statement s = c.createStatement()) {
            s.execute("create database " + DRILL_DB);
        } catch (SQLException e) {
            if (!"42P04".equals(e.getSQLState())) { // 42P04 = database already exists
                throw e;
            }
        }
        drillUrl = swapDatabase(PostgresTestContainer.INSTANCE.getJdbcUrl(), DRILL_DB);

        // init 脚本只在默认库执行；演练库需要自己建 vector 扩展（V11 依赖它）。
        try (Connection c = DriverManager.getConnection(drillUrl,
                PostgresTestContainer.INSTANCE.getUsername(),
                PostgresTestContainer.INSTANCE.getPassword());
             Statement s = c.createStatement()) {
            s.execute("create extension if not exists vector");
        }
    }

    private static Connection baseConnection() throws SQLException {
        return DriverManager.getConnection(
                PostgresTestContainer.INSTANCE.getJdbcUrl(),
                PostgresTestContainer.INSTANCE.getUsername(),
                PostgresTestContainer.INSTANCE.getPassword());
    }

    /** 把 JDBC URL 里的库名换掉，保留原有查询参数。 */
    static String swapDatabase(String url, String database) {
        return url.replaceFirst("/[^/?]+(\\?|$)", "/" + database + "$1");
    }

    private Flyway flyway() {
        return Flyway.configure()
                .dataSource(drillUrl,
                        PostgresTestContainer.INSTANCE.getUsername(),
                        PostgresTestContainer.INSTANCE.getPassword())
                .locations("classpath:db/migration")
                .load();
    }

    @Test
    @Order(1)
    @DisplayName("V1 迁移：建出 app schema，Flyway 历史记录全部成功")
    void v1CreatesAppSchema() throws Exception {
        var result = flyway().migrate();
        assertThat(result.migrationsExecuted).isGreaterThanOrEqualTo(1);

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
    @DisplayName("重复迁移不重复执行（幂等）")
    void migrationIsIdempotent() {
        assertThat(flyway().migrate().migrationsExecuted).isZero();
    }

    @Test
    @Order(5)
    @DisplayName("回滚演练：执行 U1 后 app schema 消失，清空历史后可重新前滚")
    void downThenUpDrill() throws Exception {
        int totalMigrations = queryInt("select count(*) from flyway_schema_history");

        // 1) 清理演练库里的教学 schema，再执行 V1 的回滚脚本。
        execute("drop schema teaching_workflow cascade");
        executeSqlResource(ROLLBACK_V1);
        assertThat(queryInt("select count(*) from information_schema.schemata where schema_name = 'app'"))
                .as("U1 执行后 app schema 应不存在")
                .isEqualTo(0);

        // 2) Flyway 社区版没有 undo：历史表仍认为迁移已应用。
        //    演练时必须把历史清空（真实环境的回滚会走"恢复备份"，不是这条路径）。
        execute("delete from flyway_schema_history");

        // 3) 重新前滚：V1、V2 会按顺序重新执行
        assertThat(flyway().migrate().migrationsExecuted).isEqualTo(totalMigrations);
        assertThat(queryInt("select count(*) from information_schema.schemata where schema_name = 'app'"))
                .as("重新前滚后 app schema 应恢复")
                .isEqualTo(1);
        assertThat(queryInt("select count(*) from information_schema.tables "
                + "where table_schema = 'app' and table_name = 'users'")).isEqualTo(1);
        assertThat(queryInt("select count(*) from information_schema.tables "
                + "where table_schema = 'teaching_workflow' and table_name = 'study_sessions'")).isEqualTo(1);
    }

    // ---------- helpers ----------

    private Connection conn() throws SQLException {
        return DriverManager.getConnection(drillUrl,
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
