package com.notesagent.study.teach;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.notesagent.api.ApiException;
import com.notesagent.audit.AuditPort;
import com.notesagent.study.BudgetValidator;
import com.notesagent.study.ExplanationService;
import com.notesagent.study.StepRepository;
import com.notesagent.terms.Term;
import com.notesagent.terms.TermRepository;
import com.notesagent.tenant.TenantContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * "让 Agent 讲解"（学习者视角的唯一入口）。
 *
 * <p>完整链路：**模型生成提案 → 内核校验 → 不合格则带原因重写 → 通过才落库**。
 * 一次性与流式两条路径共用同一套重试规则。
 */
@Service
public class TeachService {

    private static final int MAX_KERNEL_RETRIES = 2;

    private static final Logger log = LoggerFactory.getLogger(TeachService.class);

    /** 虚拟线程执行器：SSE 长连接不占用平台线程（Java 21）。 */
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final ObjectMapper mapper = new ObjectMapper();

    private final ObjectProvider<ExplanationProposer> proposerProvider;
    private final ExplanationService explanations;
    private final StepRepository steps;
    private final BudgetValidator budget;
    private final ObjectProvider<AuditPort> auditProvider;
    private final TermRepository terms;
    private final com.notesagent.retrieval.MaterialService materials;

    public TeachService(ObjectProvider<ExplanationProposer> proposerProvider,
                        ExplanationService explanations, StepRepository steps,
                        BudgetValidator budget, ObjectProvider<AuditPort> auditProvider,
                        TermRepository terms,
                        com.notesagent.retrieval.MaterialService materials) {
        this.proposerProvider = proposerProvider;
        this.explanations = explanations;
        this.steps = steps;
        this.budget = budget;
        this.auditProvider = auditProvider;
        this.terms = terms;
        this.materials = materials;
    }

    // ---------- 一次性 ----------

    public Map<String, Object> teach(UUID termId) {
        UUID ownerId = TenantContext.require();
        ExplanationProposer proposer = requireProposer();
        int remaining = remainingBudget(ownerId, termId);
        String termName = displayName(ownerId, termId);
        var refs = materials.forQuery(termName, 3);

        String lastError = null;
        for (int attempt = 0; attempt <= MAX_KERNEL_RETRIES; attempt++) {
            ExplanationProposer.Proposal proposal =
                    proposer.propose(ownerId, termId, remaining, lastError, refs);
            try {
                Map<String, Object> result = commit(termId, proposal);
                Map<String, Object> body = new LinkedHashMap<>(result);
                body.put("agentAttempts", attempt + 1);
                body.put("materials", materials.titles(refs));
                body.put("materialReferences", materials.references(refs));
                return body;
            } catch (ApiException e) {
                if (isRetryable(e.code())) {
                    lastError = e.code() + "：" + e.getMessage();
                    continue;
                }
                throw e;
            }
        }
        throw new ApiException(409, "AGENT_TEACH_FAILED",
                "Agent 连续 " + (MAX_KERNEL_RETRIES + 1) + " 次未能产出合规讲解。最后一次原因：" + lastError);
    }

    // ---------- 流式（SSE） ----------

    public SseEmitter streamTeach(UUID termId, UUID conversationId) {
        final UUID ownerId = TenantContext.require();
        SseEmitter emitter = new SseEmitter(180_000L);

        executor.execute(() -> {
            TenantContext.set(ownerId);
            try {
                streamTeachCore(ownerId, termId, conversationId, (name, data) -> sendEvent(emitter, name, data));
                emitter.complete();
            } catch (Exception e) {
                log.warn("流式讲解失败: {}", e.getMessage());
                sendEvent(emitter, "error", Map.of(
                        "code", "AGENT_STREAM_FAILED",
                        "message", String.valueOf(e.getMessage())));
                emitter.complete();
            } finally {
                TenantContext.clear();
            }
        });

        return emitter;
    }

    /** 事件出口：SSE 适配器与测试共用。 */
    public interface TeachSink {
        void send(String name, Map<String, Object> data);
    }

    /**
     * 流式讲解的**核心**（同步、可测）：草稿 → 内核校验 → 不合格带原因重写。
     *
     * <p>事件序列：delta / retry / done / audit / error。
     */
    public void streamTeachCore(UUID ownerId, UUID termId, TeachSink sink) {
        streamTeachCore(ownerId, termId, null, sink);
    }

    private void streamTeachCore(UUID ownerId, UUID termId, UUID conversationId, TeachSink sink) {
        ExplanationProposer proposer = proposerProvider.getIfAvailable();
        if (proposer == null) {
            sink.send("error", Map.of(
                    "code", "AGENT_DISABLED",
                    "message", "教学 Agent 未启用（需要 LLM_ENABLED=true 与有效密钥）"));
            return;
        }

        // 先查状态：不是 queued 就直接拒绝，不要先跑一遍模型再报错
        String status = terms.findStatus(ownerId, termId).orElse(null);
        if (status == null) {
            sink.send("error", Map.of("code", "TERM_NOT_FOUND", "message", "术语不存在"));
            return;
        }
        if (!"queued".equals(status)) {
            sink.send("error", Map.of("code", "INVALID_TRANSITION",
                    "message", "只有待解释（queued）的术语可以讲解，当前状态: " + status));
            return;
        }

        int remaining = remainingBudget(ownerId, termId);
        var refs = materials.forQuery(displayName(ownerId, termId), 3, conversationId);
        String lastError = null;

        for (int attempt = 0; attempt <= MAX_KERNEL_RETRIES; attempt++) {
            if (attempt > 0) {
                sink.send("retry", Map.of(
                        "attempt", attempt,
                        "reason", lastError == null ? "" : lastError));
            }

            ExplanationTextExtractor extractor = new ExplanationTextExtractor();
            final int[] emitted = {0};

            String raw = proposer.streamPropose(ownerId, termId, remaining, lastError, refs, chunk -> {
                String visible = extractor.accept(chunk);
                if (visible != null && visible.length() > emitted[0]) {
                    String delta = visible.substring(emitted[0]);
                    emitted[0] = visible.length();
                    sink.send("delta", Map.of("text", delta));
                }
            });

            var violations = proposer.validate(raw);
            if (!violations.isEmpty()) {
                lastError = "输出不符合契约：" + violations;
                continue;
            }

            ExplanationProposer.Proposal proposal = proposer.parseProposal(raw);
            try {
                Map<String, Object> result = commit(termId, proposal);
                Map<String, Object> done = new LinkedHashMap<>(result);
                done.put("status", "explained");
                done.put("agentAttempts", attempt + 1);
                done.put("materials", materials.titles(refs));
                done.put("materialReferences", materials.references(refs));
                sink.send("done", done);

                // 审计放在 done 之后：不拖慢用户看到讲解，失败也不影响
                emitAudit(ownerId, termId, proposal.explanation(),
                        proposal.newTerms().stream()
                                .map(ExplanationProposer.DeclaredTerm::name).toList(),
                        sink);
                return;
            } catch (ApiException e) {
                if (isRetryable(e.code())) {
                    lastError = e.code() + "：" + e.getMessage();
                    log.info("讲解被内核拒绝，准备重写（第 {} 次）：{}", attempt + 1, e.code());
                    continue;
                }
                sink.send("error", Map.of("code", e.code(), "message", e.getMessage()));
                return;
            }
        }

        sink.send("error", Map.of(
                "code", "AGENT_TEACH_FAILED",
                "message", "Agent 连续 " + (MAX_KERNEL_RETRIES + 1)
                        + " 次未能产出合规讲解：" + lastError));
    }

    // ---------- 内部 ----------

    private ExplanationProposer requireProposer() {
        ExplanationProposer proposer = proposerProvider.getIfAvailable();
        if (proposer == null) {
            throw new ApiException(503, "AGENT_DISABLED",
                    "教学 Agent 未启用（需要 LLM_ENABLED=true 与有效密钥）");
        }
        return proposer;
    }

    private int remainingBudget(UUID ownerId, UUID termId) {
        int alreadyUsed = steps.findOpen(ownerId, termId)
                .map(StepRepository.OpenStep::newTermCount).orElse(0);
        return budget.maxNewTermsPerSegment() - alreadyUsed;
    }

    private Map<String, Object> commit(UUID termId, ExplanationProposer.Proposal proposal) {
        List<ExplanationService.NewTerm> declared = proposal.newTerms().stream()
                .map(t -> new ExplanationService.NewTerm(t.name(), t.definition()))
                .toList();
        Map<String, Object> result =
                explanations.explain(termId, null, proposal.explanation(), declared);

        Map<String, Object> body = new LinkedHashMap<>(result);
        body.put("status", "explained");
        body.put("explanation", proposal.explanation());
        body.put("newTerms", declared.stream().map(ExplanationService.NewTerm::name).toList());
        return body;
    }

    private String displayName(UUID ownerId, UUID termId) {
        return terms.findById(ownerId, termId)
                .flatMap(t -> t.names().stream().filter(Term.Name::canonical)
                        .map(Term.Name::display).findFirst())
                .orElse("");
    }

    /** 讲解落库后审计：找出"被引入但没声明"的概念词，只提示不阻断。 */
    private void emitAudit(UUID ownerId, UUID termId, String explanation,
                           List<String> declaredNames, TeachSink sink) {
        AuditPort port = auditProvider.getIfAvailable();
        if (port == null || !port.enabled()) {
            return;
        }
        try {
            String termName = terms.findById(ownerId, termId)
                    .flatMap(t -> t.names().stream().filter(Term.Name::canonical)
                            .map(Term.Name::display).findFirst())
                    .orElse("");
            List<String> known = terms.listAllNames(ownerId).stream()
                    .filter(n -> "confirmed".equals(n.status()) || "declared_known".equals(n.status()))
                    .map(TermRepository.UnconfirmedName::display)
                    .distinct()
                    .toList();
            List<AuditPort.Suspected> suspected =
                    port.audit(ownerId, termName, known, declaredNames, explanation);

            // 过滤噪音：目标术语自己的名字（含别名）、以及已声明的名字，都不该被"审计"出来
            java.util.Set<String> own = new java.util.HashSet<>();
            terms.findById(ownerId, termId).ifPresent(t -> t.names().forEach(
                    n -> own.add(com.notesagent.terms.TermNameNormalizer.key(n.display()))));
            suspected = suspected.stream()
                    .filter(su -> !own.contains(
                            com.notesagent.terms.TermNameNormalizer.key(su.name())))
                    .toList();

            if (!suspected.isEmpty()) {
                sink.send("audit", Map.of("suspected", suspected.stream()
                        .map(su -> Map.of(
                                "name", su.name(),
                                "why", su.why() == null ? "" : su.why()))
                        .toList()));
            }
        } catch (Exception e) {
            log.debug("审计跳过: {}", e.getMessage());
        }
    }

    private boolean isRetryable(String code) {
        return "TERM_UNDEFINED_USED".equals(code)
                || "TERM_BUDGET_EXCEEDED".equals(code)
                || "DUPLICATE_DECLARATION".equals(code);
    }

    private void sendEvent(SseEmitter emitter, String name, Object data) {
        try {
            emitter.send(SseEmitter.event().name(name).data(mapper.writeValueAsString(data)));
        } catch (Exception e) {
            log.debug("SSE 发送失败: {}", e.getMessage());
        }
    }
}
