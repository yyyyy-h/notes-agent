package com.notesagent.study;

import com.notesagent.api.ApiException;
import com.notesagent.study.judge.JudgementPort;
import com.notesagent.terms.TermStateRepository;
import com.notesagent.tenant.TenantContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * 术语状态机（切片 3a）。
 *
 * <p>状态与守卫（对应 1A 图3 的 12 条转移，本切片实现其中 7 条）：
 * <pre>
 *   queued   --解释完成-->  explained
 *   explained --提交复述--> judging      （调用判定端口）
 *   judging  --判定失败-->  explained     （只纠错，不新增实体）
 *   judging  --判定阻塞-->  blocked       （fail-closed）
 *   judging  --用户确认-->  confirmed     （要求 LLM 判定为 pass）
 *   blocked  --重试----->  explained
 *   任意未确认 --显式放弃--> parked        （必须带理由，永不自动）
 *   confirmed --重新学习--> explained      （**仅当会话开关打开**，默认禁用）
 * </pre>
 *
 * <p>刻意没有实现"跳过停滞"的入口——规则 5 的强制停滞就是"没有这条路"。
 */
@Service
public class TermStateMachine {

    private final TermStateRepository states;
    private final RecitationRepository recitations;
    private final JudgementPort judge;
    private final StepRepository steps;
    private final StudyWorkflowClient workflow;

    public TermStateMachine(TermStateRepository states, RecitationRepository recitations,
                            JudgementPort judge, StepRepository steps, StudyWorkflowClient workflow) {
        this.states = states;
        this.recitations = recitations;
        this.judge = judge;
        this.steps = steps;
        this.workflow = workflow;
    }

    public Map<String, Object> explain(UUID termId) {
        UUID ownerId = TenantContext.require();
        String current = states.status(ownerId, termId)
                .orElseThrow(() -> new ApiException(404, "TERM_NOT_FOUND", "术语不存在"));

        if ("explained".equals(current)) {
            return stateOf(termId, current); // 幂等
        }
        if (!"queued".equals(current)) {
            throw new ApiException(409, "INVALID_TRANSITION",
                    "只有待解释（queued）的术语可以解释，当前状态: " + current);
        }
        if (!states.transition(ownerId, termId, "queued", "explained")) {
            throw new ApiException(409, "INVALID_TRANSITION", "状态已被并发修改，请刷新");
        }
        return stateOf(termId, "explained");
    }

    /** 提交复述：走三段判定的第二段（LLM），第三段（用户确认）是独立动作。 */
    public Map<String, Object> submitRestatement(UUID termId, String text, String idempotencyKey,
                                                 UUID sessionId) {
        if (workflow.enabled()) return workflow.restate(termId, sessionId, text, idempotencyKey);
        UUID ownerId = TenantContext.require();
        String current = states.status(ownerId, termId)
                .orElseThrow(() -> new ApiException(404, "TERM_NOT_FOUND", "术语不存在"));

        // 幂等：同 key 重复提交不再执行判定
        var existing = recitations.findByIdempotencyKey(ownerId, idempotencyKey);
        if (existing.isPresent()) {
            return resultOf(termId, existing.get(), current, List.of());
        }

        if (!"explained".equals(current)) {
            throw new ApiException(409, "INVALID_TRANSITION",
                    "只有已解释（explained）的术语可以提交复述，当前状态: " + current);
        }

        UUID recitationId = UUID.randomUUID();
        recitations.insertRecitation(recitationId, ownerId, sessionId, termId, text, idempotencyKey);

        // 第一段：内核前置（切片 3a 只记录"通过"，内容校验在 3b/切片 4 补齐）
        recitations.insertJudgement(UUID.randomUUID(), ownerId, recitationId, "kernel",
                "pass", "[]", null, null);

        // 第二段：判定端口（默认实现永远 blocked）
        JudgementPort.Outcome outcome = judge.judge(ownerId, termId, text);
        String verdict = switch (outcome.verdict()) {
            case PASS -> "pass";
            case FAIL -> "fail";
            case BLOCKED -> "blocked";
        };
        recitations.insertJudgement(UUID.randomUUID(), ownerId, recitationId, "llm",
                verdict, toJson(outcome.missingElements()), null, outcome.detail());

        switch (outcome.verdict()) {
            case PASS -> states.transition(ownerId, termId, "explained", "judging");
            case FAIL -> { /* 保持 explained：只纠错、不推进 */ }
            case BLOCKED -> states.transition(ownerId, termId, "explained", "blocked");
        }

        String newStatus = states.status(ownerId, termId).orElse(current);
        return resultOf(termId, recitationId, newStatus, outcome.missingElements());
    }

    /** 用户确认：必须已有一份 LLM 判定为 pass，且当前处于 judging。 */
    public Map<String, Object> confirm(UUID termId, UUID recitationId) {
        if (workflow.enabled()) return workflow.confirm(termId, recitationId);
        UUID ownerId = TenantContext.require();

        if (!recitations.recitationExists(ownerId, termId, recitationId)) {
            throw new ApiException(404, "RECITATION_NOT_FOUND", "复述记录不存在");
        }
        String llmVerdict = recitations.latestLlmVerdict(ownerId, recitationId)
                .orElseThrow(() -> new ApiException(409, "JUDGEMENT_MISSING", "该复述还没有判定"));
        if (!"pass".equals(llmVerdict)) {
            throw new ApiException(409, "JUDGEMENT_NOT_PASSED",
                    "判定未通过，不能确认掌握（双条件：LLM pass + 用户确认）");
        }

        String current = states.status(ownerId, termId)
                .orElseThrow(() -> new ApiException(404, "TERM_NOT_FOUND", "术语不存在"));
        if (!"judging".equals(current)) {
            throw new ApiException(409, "INVALID_TRANSITION",
                    "只有判定中（judging）的术语可以确认，当前状态: " + current);
        }

        recitations.insertJudgement(UUID.randomUUID(), ownerId, recitationId, "user",
                "pass", "[]", null, null);
        if (!states.transition(ownerId, termId, "judging", "confirmed")) {
            throw new ApiException(409, "INVALID_TRANSITION", "状态已被并发修改，请刷新");
        }
        states.setConfirmedBy(ownerId, termId, "judgement");
        // 一个教学段 = 一次讲解 + 复述；确认掌握即关闭该段
        steps.closeOpen(ownerId, termId);
        return stateOf(termId, "confirmed");
    }

    /** 阻塞后重试：回到"已解释"，可重新提交复述。 */
    public Map<String, Object> retryBlocked(UUID termId) {
        if (workflow.enabled()) return workflow.change(termId, "retry", null, null);
        UUID ownerId = TenantContext.require();
        if (!states.transition(ownerId, termId, "blocked", "explained")) {
            throw new ApiException(409, "INVALID_TRANSITION", "只有判定阻塞的术语可以重试");
        }
        return stateOf(termId, "explained");
    }

    /** 显式放弃：必须带理由。系统永不自动降级（M13）。 */
    public Map<String, Object> abandon(UUID termId, String reason) {
        if (workflow.enabled()) return workflow.change(termId, "abandon", null, reason);
        UUID ownerId = TenantContext.require();
        if (reason == null || reason.isBlank()) {
            throw new ApiException(400, "REASON_REQUIRED", "放弃必须填写理由");
        }
        if (!states.park(ownerId, termId, reason)) {
            throw new ApiException(409, "INVALID_TRANSITION", "已确认的术语不能直接放弃");
        }
        steps.closeOpen(ownerId, termId);
        return stateOf(termId, "parked");
    }

    /**
     * 重新学习（把已确认节点打回待复述）。
     * **默认禁用**：只有会话打开了 {@code back_edge_enabled} 才允许（D8/M4）。
     */
    public Map<String, Object> relearn(UUID termId, SessionRepository.SessionRow session) {
        if (workflow.enabled()) return workflow.change(termId, "relearn", session == null ? null : session.id(), null);
        UUID ownerId = TenantContext.require();
        if (session == null || !session.backEdgeEnabled()) {
            throw new ApiException(409, "BACKEDGE_DISABLED",
                    "「已确认 → 待复述」这条回边默认关闭，需要显式开启会话开关");
        }
        if (!states.transition(ownerId, termId, "confirmed", "explained")) {
            throw new ApiException(409, "INVALID_TRANSITION", "只有已确认的术语可以重新学习");
        }
        return stateOf(termId, "explained");
    }

    private Map<String, Object> stateOf(UUID termId, String status) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("termId", termId.toString());
        m.put("status", status);
        return m;
    }

    private Map<String, Object> resultOf(UUID termId, UUID recitationId, String status,
                                         List<String> missingElements) {
        Map<String, Object> m = stateOf(termId, status);
        m.put("recitationId", recitationId.toString());
        m.put("userActionRequired", "judging".equals(status) ? "confirm_mastery" : "revise");
        if (!missingElements.isEmpty()) {
            m.put("missingElements", missingElements);
        }
        return m;
    }

    private static String toJson(List<String> items) {
        if (items == null || items.isEmpty()) {
            return "[]";
        }
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('"').append(items.get(i).replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
        }
        return sb.append(']').toString();
    }

    /**
     * **自认掌握**（R27）：判定未通过时，用户仍可宣布自己会了。
     *
     * <p>证据必须诚实：只允许从 `explained` / `blocked` 进入，
     * 且 `confirmed_by = 'self'`——界面与统计都能看出"没有判定证据"。
     * 已确认的术语不能再次自认（幂等）。
     */
    public Map<String, Object> selfConfirm(UUID termId) {
        if (workflow.enabled()) return workflow.change(termId, "self-confirm", null, null);
        UUID ownerId = TenantContext.require();
        String current = states.status(ownerId, termId)
                .orElseThrow(() -> new ApiException(404, "TERM_NOT_FOUND", "术语不存在"));

        if ("confirmed".equals(current)) {
            return stateOf(termId, "confirmed");
        }
        if (!"explained".equals(current) && !"blocked".equals(current)) {
            throw new ApiException(409, "INVALID_TRANSITION",
                    "只有已讲解（explained）或被阻塞（blocked）的术语可以自认掌握，当前状态: " + current);
        }
        if (!states.transition(ownerId, termId, current, "confirmed")) {
            throw new ApiException(409, "INVALID_TRANSITION", "状态已被并发修改，请刷新");
        }
        states.setConfirmedBy(ownerId, termId, "self");
        steps.closeOpen(ownerId, termId);
        return stateOf(termId, "confirmed");
    }
}
