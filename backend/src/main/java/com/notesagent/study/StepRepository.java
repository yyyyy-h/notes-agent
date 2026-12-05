package com.notesagent.study;

import com.notesagent.tenant.TenantAwareJdbc;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;

/** 教学段落库（术语预算的持久化计量）。 */
@Repository
public class StepRepository {

    /** 一个开放中的教学段。 */
    public record OpenStep(UUID id, int newTermCount, String explanationText) {
    }

    private final TenantAwareJdbc tenantJdbc;

    public StepRepository(TenantAwareJdbc tenantJdbc) {
        this.tenantJdbc = tenantJdbc;
    }

    public Optional<OpenStep> findOpen(UUID ownerId, UUID objectiveTermId) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                        "select id, new_term_count, explanation_text from app.session_steps "
                                + "where owner_id = ? and objective_term_id = ? and status = 'open' "
                                + "order by opened_at desc limit 1",
                        (rs, n) -> new OpenStep(
                                rs.getObject("id", UUID.class),
                                rs.getInt("new_term_count"),
                                rs.getString("explanation_text")),
                        ownerId, objectiveTermId)
                .stream().findFirst());
    }

    /** 该目标术语最近一次讲解原文（生成笔记草稿用）。 */
    public java.util.Optional<String> latestExplanation(UUID ownerId, UUID objectiveTermId) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                        "select explanation_text from app.session_steps "
                                + "where owner_id = ? and objective_term_id = ? "
                                + "order by opened_at desc limit 1",
                        (rs, n) -> rs.getString("explanation_text"),
                        ownerId, objectiveTermId)
                .stream().findFirst());
    }

    public UUID openStep(UUID ownerId, UUID sessionId, UUID objectiveTermId, String text,
                         int newTermCount, List<UUID> newTermIds) {
        UUID stepId = UUID.randomUUID();
        tenantJdbc.inTenant(ownerId, jdbc -> {
            Long seq = jdbc.queryForObject(
                    "select coalesce(max(seq), 0) + 1 from app.session_steps "
                            + "where owner_id = ? and objective_term_id = ?",
                    Long.class, ownerId, objectiveTermId);
            jdbc.update(
                    "insert into app.session_steps (id, owner_id, session_id, objective_term_id, seq, "
                            + "explanation_text, new_term_count) values (?, ?, ?, ?, ?, ?, ?)",
                    stepId, ownerId, sessionId, objectiveTermId, seq, text, newTermCount);
            for (UUID termId : newTermIds) {
                jdbc.update("insert into app.session_step_new_terms (step_id, term_id) values (?, ?)",
                        stepId, termId);
            }
            return null;
        });
        return stepId;
    }

    /** 在已有段上追加讲解内容与新增术语（重试不重置预算）。 */
    public void appendToStep(UUID ownerId, UUID stepId, String text, int newTermCount,
                             List<UUID> newTermIds) {
        updateStep(ownerId, stepId, "\n\n" + text, newTermCount, newTermIds, true);
    }

    public void replaceExplanation(UUID ownerId, UUID stepId, String text, int newTermCount, List<UUID> newTermIds) {
        updateStep(ownerId, stepId, text, newTermCount, newTermIds, false);
    }

    private void updateStep(UUID ownerId, UUID stepId, String text, int newTermCount,
                            List<UUID> newTermIds, boolean append) {
        tenantJdbc.inTenant(ownerId, jdbc -> {
            jdbc.update(
                    "update app.session_steps set explanation_text = " + (append ? "explanation_text || ?" : "?") + ", "
                            + "new_term_count = ? where id = ? and owner_id = ?",
                    text, newTermCount, stepId, ownerId);
            for (UUID termId : newTermIds) {
                jdbc.update("insert into app.session_step_new_terms (step_id, term_id) "
                        + "values (?, ?) on conflict do nothing", stepId, termId);
            }
            return null;
        });
    }

    public int countNewTerms(UUID ownerId, UUID stepId) {
        Long n = tenantJdbc.inTenant(ownerId, jdbc -> jdbc.queryForObject(
                "select count(*) from app.session_step_new_terms where step_id = ?",
                Long.class, stepId));
        return n == null ? 0 : n.intValue();
    }
}
