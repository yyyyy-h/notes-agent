package com.notesagent.study;

import com.notesagent.tenant.TenantAwareJdbc;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;

/** 复述与判定记录（只追加）。 */
@Repository
public class RecitationRepository {

    /** 判定行。 */
    public record JudgementRow(UUID id, String stage, String verdict, String missingElements,
                               UUID overrideOf, String reason) {
    }

    private final TenantAwareJdbc tenantJdbc;

    public RecitationRepository(TenantAwareJdbc tenantJdbc) {
        this.tenantJdbc = tenantJdbc;
    }

    public Optional<UUID> findByIdempotencyKey(UUID ownerId, String key) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                        "select id from teaching_workflow.recitations where owner_id = ? and idempotency_key = ?",
                        (rs, n) -> rs.getObject("id", UUID.class), ownerId, key)
                .stream().findFirst());
    }

    public void insertRecitation(UUID id, UUID ownerId, UUID sessionId, UUID termId,
                                 String text, String idempotencyKey) {
        tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update(
                "insert into teaching_workflow.recitations (id, owner_id, session_id, term_id, text, idempotency_key) "
                        + "values (?, ?, ?, ?, ?, ?)",
                id, ownerId, sessionId, termId, text, idempotencyKey));
    }

    public void insertJudgement(UUID id, UUID ownerId, UUID recitationId, String stage,
                                String verdict, String missingElementsJson, UUID overrideOf,
                                String reason) {
        tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update(
                "insert into teaching_workflow.judgements (id, owner_id, recitation_id, stage, verdict, "
                        + "missing_elements, override_of, reason) values (?, ?, ?, ?, ?, "
                        + "cast(? as jsonb), ?, ?)",
                id, ownerId, recitationId, stage, verdict, missingElementsJson, overrideOf, reason));
    }

    public List<JudgementRow> judgementsOf(UUID ownerId, UUID recitationId) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                "select id, stage, verdict, missing_elements::text as missing, override_of, reason "
                        + "from teaching_workflow.judgements where owner_id = ? and recitation_id = ? "
                        + "order by created_at asc",
                (rs, n) -> new JudgementRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("stage"),
                        rs.getString("verdict"),
                        rs.getString("missing"),
                        rs.getObject("override_of", UUID.class),
                        rs.getString("reason")),
                ownerId, recitationId));
    }

    /** 最近一条 LLM 判定的结论（用于确认时的守卫）。 */
    public Optional<String> latestLlmVerdict(UUID ownerId, UUID recitationId) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                        "select verdict from teaching_workflow.judgements where owner_id = ? and recitation_id = ? "
                                + "and stage = 'llm' order by created_at desc limit 1",
                        (rs, n) -> rs.getString("verdict"), ownerId, recitationId)
                .stream().findFirst());
    }

    public Optional<UUID> latestPassingRecitation(UUID ownerId, UUID termId) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query("""
                        select r.id from teaching_workflow.recitations r
                        join teaching_workflow.judgements j on j.recitation_id = r.id and j.owner_id = r.owner_id
                        where r.owner_id = ? and r.term_id = ? and j.stage = 'llm' and j.verdict = 'pass'
                        order by j.created_at desc, j.id desc limit 1
                        """, (rs, i) -> rs.getObject("id", UUID.class), ownerId, termId)
                .stream().findFirst());
    }

    public boolean recitationExists(UUID ownerId, UUID termId, UUID recitationId) {
        Long n = tenantJdbc.inTenant(ownerId, jdbc -> jdbc.queryForObject(
                "select count(*) from teaching_workflow.recitations where id = ? and owner_id = ? and term_id = ?",
                Long.class, recitationId, ownerId, termId));
        return n != null && n > 0;
    }
}
