package com.notesagent.review;

import com.notesagent.tenant.TenantAwareJdbc;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Repository;

/** 周报需要的聚合查询（只读）。 */
@Repository
public class ReviewRepository {

    private final TenantAwareJdbc tenantJdbc;

    public ReviewRepository(TenantAwareJdbc tenantJdbc) {
        this.tenantJdbc = tenantJdbc;
    }

    /** 一段时间内的学习动作计数。 */
    public record Counts(int explanations, int restatements, int judgements,
                         int judgementsPassed, int notesAdded) {
    }

    public Counts counts(UUID ownerId, Instant since) {
        return tenantJdbc.inTenant(ownerId, jdbc -> {
            int explanations = count(jdbc,
                    "select count(*) from app.session_steps where owner_id = ? and opened_at >= ?",
                    ownerId, since);
            int restatements = count(jdbc,
                    "select count(*) from teaching_workflow.recitations where owner_id = ? and created_at >= ?",
                    ownerId, since);
            int judgements = count(jdbc,
                    "select count(*) from teaching_workflow.judgements where owner_id = ? and created_at >= ?",
                    ownerId, since);
            int passed = count(jdbc,
                    "select count(*) from teaching_workflow.judgements "
                            + "where owner_id = ? and created_at >= ? and verdict = 'pass'",
                    ownerId, since);
            int notes = count(jdbc,
                    "select count(*) from app.notes "
                            + "where owner_id = ? and created_at >= ? and deleted_at is null",
                    ownerId, since);
            return new Counts(explanations, restatements, judgements, passed, notes);
        });
    }

    private static int count(org.springframework.jdbc.core.JdbcTemplate jdbc, String sql,
                             Object... args) {
        // JDBC 不认识 java.time.Instant，统一转成 Timestamp 再绑定
        Object[] bound = new Object[args.length];
        for (int i = 0; i < args.length; i++) {
            bound[i] = args[i] instanceof Instant instant
                    ? java.sql.Timestamp.from(instant) : args[i];
        }
        Integer n = jdbc.queryForObject(sql, Integer.class, bound);
        return n == null ? 0 : n;
    }

    /** 待解释队列（最早入队在前），返回 "termId|名称"。 */
    public List<String> queuedNames(UUID ownerId, int limit) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                "select t.id, n.display from app.terms t "
                        + "join app.term_names n on n.term_id = t.id and n.kind = 'canonical' "
                        + "where t.owner_id = ? and t.status = 'queued' and t.archived_at is null "
                        + "order by t.status_changed_at asc limit ?",
                (rs, i) -> rs.getObject("id", UUID.class) + "|" + rs.getString("display"),
                ownerId, limit));
    }
}
