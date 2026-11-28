package com.notesagent.study;

import com.notesagent.api.ApiException;
import com.notesagent.tenant.TenantContext;
import com.notesagent.terms.EdgeRepository;
import com.notesagent.terms.TermRepository;
import com.notesagent.terms.TermStateRepository;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * 学习会话服务（切片 3a）。
 *
 * <p>职责只有两件事：给出"当前该教哪个术语"，以及**在未确认时拒绝推进**。
 * 这就是规则 5（强制停滞）的全部：不是提示模型别跳，而是**没有推进的接口**。
 *
 * <p>教学顺序由计划图推导（前置在前），不存派生状态——避免"图改了但会话里的顺序没变"。
 */
@Service
public class SessionService {

    private final SessionRepository sessions;
    private final TermStateRepository states;
    private final TermRepository terms;
    private final EdgeRepository edges;
    private final RecitationRepository recitations;
    private final StudyWorkflowClient workflow;

    public SessionService(SessionRepository sessions, TermStateRepository states,
                          TermRepository terms, EdgeRepository edges, RecitationRepository recitations,
                          StudyWorkflowClient workflow) {
        this.sessions = sessions;
        this.states = states;
        this.terms = terms;
        this.edges = edges;
        this.recitations = recitations;
        this.workflow = workflow;
    }

    public Map<String, Object> start(UUID targetTermId) {
        if (workflow.enabled()) return workflow.start(targetTermId);
        UUID ownerId = TenantContext.require();
        terms.findById(ownerId, targetTermId)
                .orElseThrow(() -> new ApiException(404, "TERM_NOT_FOUND", "目标术语不存在"));

        // 同一目标已有活跃会话 → 直接返回（幂等，避免重复开课）
        Optional<UUID> existing = sessions.findActiveByTarget(ownerId, targetTermId);
        if (existing.isPresent()) {
            return view(ownerId, sessions.find(ownerId, existing.get()).orElseThrow());
        }

        List<UUID> order = teachingOrder(ownerId, targetTermId);
        UUID first = firstUnconfirmed(ownerId, order).orElse(order.get(order.size() - 1));

        UUID id = UUID.randomUUID();
        sessions.insert(id, ownerId, targetTermId, first);
        return view(ownerId, sessions.find(ownerId, id).orElseThrow());
    }

    public Map<String, Object> get(UUID sessionId) {
        if (workflow.enabled()) return workflow.get(sessionId);
        UUID ownerId = TenantContext.require();
        return view(ownerId, sessions.find(ownerId, sessionId)
                .orElseThrow(() -> new ApiException(404, "SESSION_NOT_FOUND", "会话不存在")));
    }

    /** 推进到下一个术语。当前术语未确认 → 409 STALL_NOT_CONFIRMED。 */
    public Map<String, Object> next(UUID sessionId) {
        if (workflow.enabled()) return workflow.next(sessionId);
        UUID ownerId = TenantContext.require();
        SessionRepository.SessionRow session = sessions.find(ownerId, sessionId)
                .orElseThrow(() -> new ApiException(404, "SESSION_NOT_FOUND", "会话不存在"));

        if (!"active".equals(session.status())) {
            throw new ApiException(409, "SESSION_NOT_ACTIVE", "会话已结束: " + session.status());
        }

        UUID current = session.currentTermId();
        String currentStatus = current == null ? null : states.status(ownerId, current).orElse(null);
        if (current != null && !"confirmed".equals(currentStatus)) {
            throw new ApiException(409, "STALL_NOT_CONFIRMED",
                    "强制停滞：当前术语尚未确认（status=" + currentStatus + "），不能推进");
        }

        List<UUID> order = teachingOrder(ownerId, session.targetTermId());
        Optional<UUID> nextTerm = firstUnconfirmed(ownerId, order);

        if (nextTerm.isEmpty()) {
            sessions.advance(ownerId, sessionId, null, "completed");
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("sessionId", sessionId.toString());
            body.put("completed", true);
            body.put("message", "该目标的全部前置节点已确认");
            return body;
        }

        sessions.advance(ownerId, sessionId, nextTerm.get(), "active");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sessionId", sessionId.toString());
        body.put("completed", false);
        body.put("currentTermId", nextTerm.get().toString());
        return body;
    }

    // ---------- 内部 ----------

    private Map<String, Object> view(UUID ownerId, SessionRepository.SessionRow row) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("sessionId", row.id().toString());
        m.put("targetTermId", row.targetTermId().toString());
        m.put("status", row.status());
        m.put("backEdgeEnabled", row.backEdgeEnabled());
        if (row.currentTermId() != null) {
            m.put("currentTermId", row.currentTermId().toString());
            String status = states.status(ownerId, row.currentTermId()).orElse(null);
            m.put("currentTermStatus", status);
            if ("judging".equals(status)) {
                recitations.latestPassingRecitation(ownerId, row.currentTermId())
                        .ifPresent(id -> m.put("pendingRecitationId", id.toString()));
            }
        }
        return m;
    }

    /** 计划图上的教学顺序：前置在前、目标在后。 */
    List<UUID> teachingOrder(UUID ownerId, UUID target) {
        Map<UUID, List<UUID>> prereqs = new HashMap<>();
        for (EdgeRepository.EdgeRow e : edges.listActiveByLayer(ownerId, EdgeServicePlan.LAYER)) {
            prereqs.computeIfAbsent(e.to(), k -> new ArrayList<>()).add(e.from());
        }
        LinkedHashSet<UUID> order = new LinkedHashSet<>();
        visit(target, prereqs, order, new HashSet<>());
        return new ArrayList<>(order);
    }

    private void visit(UUID node, Map<UUID, List<UUID>> prereqs, LinkedHashSet<UUID> order,
                       HashSet<UUID> visiting) {
        if (order.contains(node) || !visiting.add(node)) {
            return;
        }
        for (UUID p : prereqs.getOrDefault(node, List.of())) {
            visit(p, prereqs, order, visiting);
        }
        visiting.remove(node);
        order.add(node);
    }

    private Optional<UUID> firstUnconfirmed(UUID ownerId, List<UUID> order) {
        for (UUID t : order) {
            String status = states.status(ownerId, t).orElse("unknown");
            if (!"confirmed".equals(status) && !"declared_known".equals(status)) {
                return Optional.of(t);
            }
        }
        return Optional.empty();
    }

    /** 计划层常量（放在这里避免与 EdgeService 循环依赖）。 */
    private static final class EdgeServicePlan {
        static final String LAYER = "plan";
    }
}
