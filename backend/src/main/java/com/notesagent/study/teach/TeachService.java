package com.notesagent.study.teach;

import com.notesagent.api.ApiException;
import com.notesagent.study.BudgetValidator;
import com.notesagent.study.ExplanationService;
import com.notesagent.study.StepRepository;
import com.notesagent.tenant.TenantContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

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
}
