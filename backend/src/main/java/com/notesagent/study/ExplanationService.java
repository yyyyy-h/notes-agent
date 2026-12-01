package com.notesagent.study;

import com.notesagent.api.ApiException;
import com.notesagent.terms.TermNameNormalizer;
import com.notesagent.terms.TermIntakeService;
import com.notesagent.tenant.TenantAwareJdbc;
import com.notesagent.tenant.TenantContext;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * 讲解提交（规则 2 与规则 3 的执行点）。
 *
 * <p>锁定目标术语后提交讲解。术语状态和教学段在同一事务提交，校验失败会全部回滚。
 */
@Service
public class ExplanationService {

    /** 声明的新术语。 */
    public record NewTerm(String name, String definition) {
    }

    private final BudgetValidator budget;
    private final TermIntakeService intake;
    private final StepRepository steps;
    private final TenantAwareJdbc tenantJdbc;

    public ExplanationService(BudgetValidator budget, TermIntakeService intake, StepRepository steps,
                              TenantAwareJdbc tenantJdbc) {
        this.budget = budget;
        this.intake = intake;
        this.steps = steps;
        this.tenantJdbc = tenantJdbc;
    }

    public Map<String, Object> explain(UUID termId, UUID sessionId, String text,
                                       List<NewTerm> newTerms) {
        UUID ownerId = TenantContext.require();
        return tenantJdbc.inTenant(ownerId, jdbc -> {
            String state = jdbc.queryForObject("select teaching_workflow.accept_explanation(?)", String.class, termId);
            if ("missing".equals(state)) {
                throw new ApiException(404, "TERM_NOT_FOUND", "术语不存在");
            }
            if (!"explained".equals(state)) {
                throw new ApiException(409, "INVALID_TRANSITION", "只有待解释的术语可以解释，当前状态: " + state);
            }
            return saveExplanation(ownerId, termId, sessionId, text, newTerms);
        });
    }

    private Map<String, Object> saveExplanation(UUID ownerId, UUID termId, UUID sessionId, String text,
                                                List<NewTerm> newTerms) {
        List<NewTerm> declared = newTerms == null ? List.of() : newTerms;

        // 1) 归一化声明名
        List<String> keys = new ArrayList<>();
        for (NewTerm t : declared) {
            keys.add(TermNameNormalizer.key(t.name()));
        }
        Set<String> keySet = new LinkedHashSet<>(keys);

        // 2) 预算：与已有开放段累计（重试不重置）
        var open = steps.findOpen(ownerId, termId);
        int alreadyUsed = open.map(StepRepository.OpenStep::newTermCount).orElse(0);
        budget.checkNoDuplicateDeclarations(keys);
        budget.checkBudget(alreadyUsed, declared.size());

        // 3) 未定义词扫描（目标术语与本次声明的不算）
        budget.checkNoUndefinedTerms(ownerId, termId, text, keySet);

        // 4) 通过校验后才产生副作用
        List<UUID> newTermIds = new ArrayList<>();
        for (NewTerm t : declared) {
            newTermIds.add(intake.introduce(t.name(), t.definition()));
        }

        if (open.isPresent()) {
            steps.appendToStep(ownerId, open.get().id(), text,
                    alreadyUsed + declared.size(), newTermIds);
        } else {
            steps.openStep(ownerId, sessionId, termId, text, declared.size(), newTermIds);
        }

        return Map.of(
                "termId", termId.toString(),
                "status", "explained",
                "newTermCount", alreadyUsed + declared.size(),
                "newTermIds", newTermIds.stream().map(UUID::toString).toList());
    }
}
