package com.notesagent.auth;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 账号仓储。
 *
 * <p>注意：`app.users` **不启用 RLS**（见 V2 迁移注释）。因此这里的访问必须极端克制：
 * 只有"按用户名查"和"按 id 查"两种，绝不提供"列出所有用户"的能力。
 */
@Repository
public class UserRepository {

    /** 账号行。不包含 password_hash 以外任何敏感字段。 */
    public record UserRow(UUID id, String username, String passwordHash, String status) {
    }

    private final JdbcTemplate jdbc;

    public UserRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<UserRow> findByUsername(String username) {
        List<UserRow> rows = jdbc.query(
                "select id, username, password_hash, status from app.users where username = ?",
                (rs, n) -> new UserRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("username"),
                        rs.getString("password_hash"),
                        rs.getString("status")),
                username);
        return rows.stream().findFirst();
    }

    public Optional<UserRow> findById(UUID id) {
        List<UserRow> rows = jdbc.query(
                "select id, username, password_hash, status from app.users where id = ?",
                (rs, n) -> new UserRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("username"),
                        rs.getString("password_hash"),
                        rs.getString("status")),
                id);
        return rows.stream().findFirst();
    }

    public void insert(UUID id, String username, String passwordHash) {
        jdbc.update("insert into app.users (id, username, password_hash) values (?, ?, ?)",
                id, username, passwordHash);
    }

    public void updatePassword(UUID id, String passwordHash) {
        jdbc.update(
                "update app.users set password_hash = ?, password_changed_at = now(), updated_at = now() "
                        + "where id = ?",
                passwordHash, id);
    }

    public long count() {
        Long n = jdbc.queryForObject("select count(*) from app.users", Long.class);
        return n == null ? 0 : n;
    }
}
