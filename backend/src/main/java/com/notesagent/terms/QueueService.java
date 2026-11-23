package com.notesagent.terms;

import com.notesagent.api.ApiException;
import com.notesagent.tenant.TenantAwareJdbc;
import com.notesagent.tenant.TenantContext;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * 待解释队列（用户级）。
 *
 * <p>本切片只做**队列自身**：入队、出队、按顺序列出。
 * 术语状态的迁移（queued → explained …）属于状态机，在切片 3 与判定流水线一起做。
 * 这样切是为了让"队列持久化"这件事能被独立验证，而不是和数据模型、状态机搅在一起。
 */
@Service
public class QueueService {

    private final TenantAwareJdbc tenantJdbc;
    private final TermRepository terms;
    private final TermStateRepository states;

    public QueueService(TenantAwareJdbc tenantJdbc, TermRepository terms,
                        TermStateRepository states) {
        this.tenantJdbc = tenantJdbc;
        this.terms = terms;
        this.states = states;
    }

    /**
     * 幂等入队：已在队列里就当成功。
     *
     * <p>用途：讲解里声明的新术语可能是"库里已有、且已在队列"的词。
     * 那种情况下重复入队不该让整次讲解失败——它本来就满足"先入队"。
     */
    public void enqueueIfAbsent(UUID termId) {
        UUID ownerId = TenantContext.require();
        Long open = tenantJdbc.inTenant(ownerId, jdbc -> jdbc.queryForObject(
                "select count(*) from app.term_queue where owner_id = ? and term_id = ? and popped_at is null",
                Long.class, ownerId, termId));
        if (open != null && open > 0) {
            return;
        }
        enqueue(termId);
    }

    public Map<String, Object> enqueue(UUID termId) {
        UUID ownerId = TenantContext.require();
        terms.findById(ownerId, termId)
                .orElseThrow(() -> new ApiException(404, "TERM_NOT_FOUND", "术语不存在"));

        Long open = tenantJdbc.inTenant(ownerId, jdbc -> jdbc.queryForObject(
                "select count(*) from app.term_queue where owner_id = ? and term_id = ? and popped_at is null",
                Long.class, ownerId, termId));
        if (open != null && open > 0) {
            throw new ApiException(409, "QUEUE_DUPLICATE", "该术语已在队列中");
        }

        Long nextPosition = tenantJdbc.inTenant(ownerId, jdbc -> jdbc.queryForObject(
                "select coalesce(max(position), 0) + 1 from app.term_queue where owner_id = ?",
                Long.class, ownerId));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("termId", termId.toString());
        body.put("position", nextPosition);

        tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update(
                "insert into app.term_queue (id, owner_id, term_id, position) values (?, ?, ?, ?)",
                UUID.randomUUID(), ownerId, termId, nextPosition));

        // 入队即进入"待解释"状态：规则 3 要求新术语先入队，解释只能从 queued 出发。
        // 只有 unknown 会被迁移；已是 declared_known / parked 等状态的不动（那是用户的判断）。
        states.status(ownerId, termId)
                .filter("unknown"::equals)
                .ifPresent(s -> states.transition(ownerId, termId, "unknown", "queued"));

        return body;
    }

    /** 出队（把队首移出队列）。队列为空时报 404。 */
    public Map<String, Object> popHead() {
        UUID ownerId = TenantContext.require();
        List<UUID> head = tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                "select term_id from app.term_queue where owner_id = ? and popped_at is null "
                        + "order by position asc limit 1",
                (rs, n) -> rs.getObject("term_id", UUID.class), ownerId));

        if (head.isEmpty()) {
            throw new ApiException(404, "QUEUE_EMPTY", "待解释队列为空");
        }
        UUID termId = head.get(0);
        tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update(
                "update app.term_queue set popped_at = now() "
                        + "where owner_id = ? and term_id = ? and popped_at is null",
                ownerId, termId));
        return Map.of("termId", termId.toString());
    }

    /** 按入队顺序列出仍在队列中的条目。 */
    public List<Map<String, Object>> list() {
        UUID ownerId = TenantContext.require();
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                        "select q.term_id, q.position, n.display "
                                + "from app.term_queue q "
                                + "join app.term_names n on n.term_id = q.term_id and n.kind = 'canonical' "
                                + "where q.owner_id = ? and q.popped_at is null "
                                + "order by q.position asc",
                        (rs, rowNum) -> {
                            Map<String, Object> m = new LinkedHashMap<>();
                            m.put("termId", rs.getObject("term_id", UUID.class).toString());
                            m.put("position", rs.getLong("position"));
                            m.put("display", rs.getString("display"));
                            return m;
                        },
                        ownerId)
                .stream().toList());
    }
}
