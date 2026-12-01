package com.notesagent.study;

import com.notesagent.tenant.TenantAwareJdbc;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 会话仓储（只存位点，不存派生状态）。 */
@Repository("studySessionRepository")
public class SessionRepository {

    /** 会话行。 */
    public record SessionRow(UUID id, UUID ownerId, UUID targetTermId, UUID currentTermId,
                             String status, boolean backEdgeEnabled, int version) {
    }

    private final TenantAwareJdbc tenantJdbc;

    public SessionRepository(TenantAwareJdbc tenantJdbc) {
        this.tenantJdbc = tenantJdbc;
    }

    public Optional<SessionRow> find(UUID ownerId, UUID sessionId) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                        "select id, owner_id, target_term_id, current_term_id, status, "
                                + "back_edge_enabled, version from teaching_workflow.study_sessions "
                                + "where id = ? and owner_id = ?",
                        (rs, n) -> new SessionRow(
                                rs.getObject("id", UUID.class),
                                rs.getObject("owner_id", UUID.class),
                                rs.getObject("target_term_id", UUID.class),
                                rs.getObject("current_term_id", UUID.class),
                                rs.getString("status"),
                                rs.getBoolean("back_edge_enabled"),
                                rs.getInt("version")),
                        sessionId, ownerId)
                .stream().findFirst());
    }

    public List<SessionRow> listActive(UUID ownerId) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                "select id, owner_id, target_term_id, current_term_id, status, back_edge_enabled, version "
                        + "from teaching_workflow.study_sessions where owner_id = ? and status = 'active' "
                        + "order by last_active_at desc",
                (rs, n) -> new SessionRow(
                        rs.getObject("id", UUID.class),
                        rs.getObject("owner_id", UUID.class),
                        rs.getObject("target_term_id", UUID.class),
                        rs.getObject("current_term_id", UUID.class),
                        rs.getString("status"),
                        rs.getBoolean("back_edge_enabled"),
                        rs.getInt("version")),
                ownerId));
    }
}
