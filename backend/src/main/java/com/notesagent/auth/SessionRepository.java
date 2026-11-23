package com.notesagent.auth;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 会话仓储。
 *
 * <p>同样不启用 RLS（理由见 V2 迁移）：校验会话时还不知道用户是谁。
 * 所有查询都以 token 摘要或 user_id 为条件，不存在"列全部会话"的入口。
 */
@Repository("authSessionRepository")
public class SessionRepository {

    /** 会话行（仅可判定有效性所需的字段）。 */
    public record SessionRow(UUID id, UUID userId, Instant expiresAt) {
    }

    private final JdbcTemplate jdbc;

    public SessionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(UUID id, UUID userId, String tokenHash, Instant expiresAt, String userAgent) {
        jdbc.update(
                "insert into app.auth_sessions (id, user_id, token_hash, expires_at, user_agent) "
                        + "values (?, ?, ?, ?, ?)",
                id, userId, tokenHash, java.sql.Timestamp.from(expiresAt), userAgent);
    }

    /** 只返回"未吊销且未过期"的会话。 */
    public Optional<SessionRow> findActiveByTokenHash(String tokenHash) {
        List<SessionRow> rows = jdbc.query(
                "select id, user_id, expires_at from app.auth_sessions "
                        + "where token_hash = ? and revoked_at is null and expires_at > now()",
                (rs, n) -> new SessionRow(
                        rs.getObject("id", UUID.class),
                        rs.getObject("user_id", UUID.class),
                        rs.getTimestamp("expires_at").toInstant()),
                tokenHash);
        return rows.stream().findFirst();
    }

    public void revoke(UUID sessionId) {
        jdbc.update("update app.auth_sessions set revoked_at = now() "
                + "where id = ? and revoked_at is null", sessionId);
    }

    /** 改密码后把该用户所有活跃会话一并吊销。 */
    public int revokeAllForUser(UUID userId) {
        return jdbc.update("update app.auth_sessions set revoked_at = now() "
                + "where user_id = ? and revoked_at is null", userId);
    }

    public long countActiveForUser(UUID userId) {
        Long n = jdbc.queryForObject(
                "select count(*) from app.auth_sessions where user_id = ? "
                        + "and revoked_at is null and expires_at > now()",
                Long.class, userId);
        return n == null ? 0 : n;
    }
}
