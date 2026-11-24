package com.notesagent.study.teach;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.notesagent.api.ApiException;
import com.notesagent.study.BudgetValidator;
import com.notesagent.study.ExplanationService;
import com.notesagent.study.StepRepository;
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
 * 一次性与流式两条路径共用同一套重试规则，区别只在"怎么把内容交给前端"。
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

    public TeachService(ObjectProvider<ExplanationProposer> proposerProvider,
                        ExplanationService explanations, StepRepository steps,
                        BudgetValidator budget) {
        this.proposerProvider = proposerProvider;
        this.explanations = explanations;
        this.steps = steps;
        this.budget = budget;
    }

    // ---------- 一次性 ----------

    public Map<String, Object> teach(UUID termId) {
        UUID ownerId = TenantContext.require();
        ExplanationProposer proposer = requireProposer();
        int remaining = remainingBudget(ownerId, termId);

        String lastError = null;
        for (int attempt = 0; attempt <= MAX_KERNEL_RETRIES; attempt++) {
            ExplanationProposer.Proposal proposal =
                    proposer.propose(ownerId, termId, remaining, lastError);
            try {
                Map<String, Object> result = commit(termId, proposal);
                Map<String, Object> body = new LinkedHashMap<>(result);
                body.put("agentAttempts", attempt + 1);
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

    /**
     * 流式讲解。事件序列：
     * <pre>
     *   event: delta  data: {"text":"…"}                    ← 边生成边推
     *   event: retry  data: {"attempt":1,"reason":"…"}      ← 上一稿被内核拒绝，前端丢弃草稿
     *   event: done   data: {"status":"explained",…}        ← 校验通过
     *   event: error  data: {"code":"…","message":"…"}      ← 彻底失败
     * </pre>
     */
    public SseEmitter streamTeach(UUID termId) {
        final UUID ownerId = TenantContext.require();
        SseEmitter emitter = new SseEmitter(180_000L);

        executor.execute(() -> {
            // 异步线程没有 ThreadLocal 上下文，必须显式带上（否则 RLS 直接查不到数据）
            TenantContext.set(ownerId);
            try {
                streamTeachCore(ownerId, termId, (name, data) -> sendEvent(emitter, name, data));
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
     * <p>调用者需自行保证 TenantContext 已设置。
     */
    public void streamTeachCore(UUID ownerId, UUID termId, TeachSink sink) {
        ExplanationProposer proposer = proposerProvider.getIfAvailable();
        if (proposer == null) {
            sink.send("error", Map.of(
                    "code", "AGENT_DISABLED",
                    "message", "教学 Agent 未启用（需要 LLM_ENABLED=true 与有效密钥）"));
            return;
        }

        int remaining = remainingBudget(ownerId, termId);
        String lastError = null;

        for (int attempt = 0; attempt <= MAX_KERNEL_RETRIES; attempt++) {
            if (attempt > 0) {
                sink.send("retry", Map.of(
                        "attempt", attempt,
                        "reason", lastError == null ? "" : lastError));
            }

            ExplanationTextExtractor extractor = new ExplanationTextExtractor();
            final int[] emitted = {0};

            String raw = proposer.streamPropose(ownerId, termId, remaining, lastError, chunk -> {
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
                sink.send("done", done);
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

    /** 把提案交给内核：校验 + 落库，并附上给前端展示的字段。 */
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
