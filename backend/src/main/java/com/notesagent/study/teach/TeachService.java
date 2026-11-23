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
 * <p>完整链路：**模型生成提案 → 内核校验 → 不合格则带原因重试 → 通过才落库**。
 * 这条链路保证：即使模型想超预算、想用未解释的词，也会被内核打回，
 * 而不是靠提示词自觉。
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

    public Map<String, Object> teach(UUID termId) {
        UUID ownerId = TenantContext.require();

        ExplanationProposer proposer = proposerProvider.getIfAvailable();
        if (proposer == null) {
            throw new ApiException(503, "AGENT_DISABLED",
                    "教学 Agent 未启用（需要 LLM_ENABLED=true 与有效密钥）");
        }

        int alreadyUsed = steps.findOpen(ownerId, termId)
                .map(StepRepository.OpenStep::newTermCount).orElse(0);
        int remaining = budget.maxNewTermsPerSegment() - alreadyUsed;

        String lastError = null;
        for (int attempt = 0; attempt <= MAX_KERNEL_RETRIES; attempt++) {
            ExplanationProposer.Proposal proposal =
                    proposer.propose(ownerId, termId, remaining, lastError);

            try {
                List<ExplanationService.NewTerm> declared = proposal.newTerms().stream()
                        .map(t -> new ExplanationService.NewTerm(t.name(), t.definition()))
                        .toList();

                Map<String, Object> result =
                        explanations.explain(termId, null, proposal.explanation(), declared);

                Map<String, Object> body = new LinkedHashMap<>(result);
                body.put("explanation", proposal.explanation());
                body.put("newTerms", declared.stream().map(ExplanationService.NewTerm::name).toList());
                body.put("agentAttempts", attempt + 1);
                return body;
            } catch (ApiException e) {
                // 只有"模型没遵守规则"这类错误才值得重试；状态类错误直接抛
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

    private boolean isRetryable(String code) {
        return "TERM_UNDEFINED_USED".equals(code)
                || "TERM_BUDGET_EXCEEDED".equals(code)
                || "DUPLICATE_DECLARATION".equals(code);
    }

    /**
     * 流式讲解（SSE）。
     *
     * <p>事件序列：
     * <pre>
     *   event: delta  data: {"text":"…"}      ← 边生成边推，用户看着字长出来
     *   event: done   data: {"status":"explained","explanation":"…","newTerms":[…]}
     *   event: error  data: {"code":"…","message":"…"}   ← 校验不过，前端丢弃草稿
     * </pre>
     *
     * <p>**关键取舍**：流给用户看的是"草稿"，只有全部收完并通过内核校验后才算数。
     * 被拒时前端会把草稿丢掉并提示原因——不能让用户以为一段非法讲解已经成立。
     */
    public SseEmitter streamTeach(UUID termId) {
        final UUID ownerId = TenantContext.require();
        SseEmitter emitter = new SseEmitter(180_000L);

        executor.execute(() -> {
            // 异步线程没有 ThreadLocal 上下文，必须显式带上（否则 RLS 直接查不到数据）
            TenantContext.set(ownerId);
            try {
                ExplanationProposer proposer = proposerProvider.getIfAvailable();
                if (proposer == null) {
                    sendEvent(emitter, "error", Map.of(
                            "code", "AGENT_DISABLED",
                            "message", "教学 Agent 未启用（需要 LLM_ENABLED=true 与有效密钥）"));
                    emitter.complete();
                    return;
                }

                int alreadyUsed = steps.findOpen(ownerId, termId)
                        .map(StepRepository.OpenStep::newTermCount).orElse(0);
                int remaining = budget.maxNewTermsPerSegment() - alreadyUsed;

                ExplanationTextExtractor extractor = new ExplanationTextExtractor();
                final int[] emitted = {0};

                String raw = proposer.streamPropose(ownerId, termId, remaining, null, chunk -> {
                    String visible = extractor.accept(chunk);
                    if (visible != null && visible.length() > emitted[0]) {
                        String delta = visible.substring(emitted[0]);
                        emitted[0] = visible.length();
                        sendEvent(emitter, "delta", Map.of("text", delta));
                    }
                });

                var violations = proposer.validate(raw);
                if (!violations.isEmpty()) {
                    // 流已经推给用户了，这里明确告知失败，让前端丢弃草稿
                    sendEvent(emitter, "error", Map.of(
                            "code", "AGENT_OUTPUT_INVALID",
                            "message", "Agent 输出不符合契约：" + violations));
                    emitter.complete();
                    return;
                }

                ExplanationProposer.Proposal proposal = proposer.parseProposal(raw);
                List<ExplanationService.NewTerm> declared = proposal.newTerms().stream()
                        .map(t -> new ExplanationService.NewTerm(t.name(), t.definition()))
                        .toList();

                Map<String, Object> result =
                        explanations.explain(termId, null, proposal.explanation(), declared);

                Map<String, Object> done = new LinkedHashMap<>(result);
                done.put("status", "explained");
                done.put("explanation", proposal.explanation());
                done.put("newTerms", declared.stream().map(ExplanationService.NewTerm::name).toList());
                sendEvent(emitter, "done", done);
                emitter.complete();
            } catch (ApiException e) {
                sendEvent(emitter, "error", Map.of("code", e.code(), "message", e.getMessage()));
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

    private void sendEvent(SseEmitter emitter, String name, Object data) {
        try {
            emitter.send(SseEmitter.event().name(name).data(mapper.writeValueAsString(data)));
        } catch (Exception e) {
            // 客户端断开等：不再重试
            log.debug("SSE 发送失败: {}", e.getMessage());
        }
    }
}
