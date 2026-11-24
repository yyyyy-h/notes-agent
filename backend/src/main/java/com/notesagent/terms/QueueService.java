package com.notesagent.terms;

import com.notesagent.api.ApiException;
import com.notesagent.tenant.TenantAwareJdbc;
import com.notesagent.tenant.TenantContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * 待解释队列 —— **派生视图**，不落表（V10）。
 *
 * <p>队列 = "状态为 queued 的术语"。真相只有一份：`terms.status`。
 * 教学顺序**不由队列决定**，而是由计划图的拓扑排序决定（SessionService）。
 *
 * <p>入队的唯一副作用是把 `unknown` 推进为 `queued`——
 * 这正是规则 3「先入队，再解释」在数据上的落点。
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
     * 幂等入队：已经是 queued（或已经走过入队）就当成功。
     *
     * <p>用途：讲解里声明的新术语可能是"库里已有、且已在队列"的词；
     * 重复入队不该让整次讲解失败。
     */
    public void enqueueIfAbsent(UUID termId) {
        UUID ownerId = TenantContext.require();
        String status = terms.findStatus(ownerId, termId).orElse(null);
        if (status == null || !"unknown".equals(status)) {
            return;
        }
        states.transition(ownerId, termId, "unknown", "queued");
    }

    /**
     * 手动入队：只允许从 `unknown` 推进。
     *
     * @throws ApiException 409 QUEUE_DUPLICATE（已在队列）/ INVALID_TRANSITION（其它状态）
     */
    public Map<String, Object> enqueue(UUID termId) {
        UUID ownerId = TenantContext.require();
        terms.findById(ownerId, termId)
                .orElseThrow(() -> new ApiException(404, "TERM_NOT_FOUND", "术语不存在"));

        String status = terms.findStatus(ownerId, termId).orElse("unknown");
        if ("queued".equals(status)) {
            throw new ApiException(409, "QUEUE_DUPLICATE", "该术语已在待解释队列中");
        }
        if (!"unknown".equals(status)) {
            throw new ApiException(409, "INVALID_TRANSITION",
                    "只有未入队（unknown）的术语可以入队，当前状态: " + status);
        }
        if (!states.transition(ownerId, termId, "unknown", "queued")) {
            throw new ApiException(409, "INVALID_TRANSITION", "状态已被并发修改，请刷新");
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("termId", termId.toString());
        body.put("status", "queued");
        return body;
    }

    /** 列表：按创建时间，列出所有待解释的术语。 */
    public List<Map<String, Object>> list() {
        UUID ownerId = TenantContext.require();
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                        "select t.id, n.display "
                                + "from app.terms t "
                                + "join app.term_names n on n.term_id = t.id and n.kind = 'canonical' "
                                + "where t.owner_id = ? and t.status = 'queued' and t.archived_at is null "
                                + "order by t.created_at asc, t.id asc",
                        (rs, rowNum) -> {
                            Map<String, Object> m = new LinkedHashMap<>();
                            m.put("termId", rs.getObject("id", UUID.class).toString());
                            m.put("display", rs.getString("display"));
                            return m;
                        },
                        ownerId)
                .stream().toList());
    }
}
