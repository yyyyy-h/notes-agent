package com.notesagent.study;

import com.notesagent.api.ApiException;
import com.notesagent.terms.TermNameNormalizer;
import com.notesagent.terms.TermRepository;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 术语预算与"未定义词"校验（规则 2 与规则 3）。
 *
 * <p>两条硬约束：
 * <ol>
 *   <li>**预算**：一个教学段最多引入 N 个新术语（默认 2）；</li>
 *   <li>**未解释不得使用**：讲解文本里若出现"已登记但未确认"的术语，且它不是本次
 *       声明的新术语、也不是当前正在讲解的目标术语 → 拒绝。</li>
 * </ol>
 *
 * <p>第 2 条用**注册表子串匹配**（确定性、可复现），不依赖模型判断。
 * 已知限制：同义改写扫不到——已作为残余风险记录（1D §3.4 / C3）。
 */
@Component
public class BudgetValidator {

    private final TermRepository terms;
    private final int maxNewTermsPerSegment;

    public BudgetValidator(TermRepository terms,
                           @Value("${budget.max-new-terms-per-segment:2}")
                           int maxNewTermsPerSegment) {
        this.terms = terms;
        this.maxNewTermsPerSegment = maxNewTermsPerSegment;
    }

    public int maxNewTermsPerSegment() {
        return maxNewTermsPerSegment;
    }

    /** 预算校验：本段累计（已有 + 本次）不得超过上限。 */
    public void checkBudget(int alreadyUsed, int declaredNow) {
        int total = alreadyUsed + declaredNow;
        if (total > maxNewTermsPerSegment) {
            throw new ApiException(409, "TERM_BUDGET_EXCEEDED",
                    "一个教学段最多引入 " + maxNewTermsPerSegment + " 个新术语；"
                            + "本段累计 " + total + " 个（此前 " + alreadyUsed
                            + " + 本次 " + declaredNow + "）");
        }
    }

    /** 同一段内不允许重复声明同一个名字。 */
    public void checkNoDuplicateDeclarations(List<String> declaredKeys) {
        Set<String> seen = new HashSet<>();
        for (String key : declaredKeys) {
            if (!seen.add(key)) {
                throw new ApiException(409, "DUPLICATE_DECLARATION", "重复声明了同一个新术语: " + key);
            }
        }
    }

    /**
     * 未定义词扫描。
     *
     * @param objectiveTermId 当前正在讲解的术语（它自身当然会出现在文本里）
     * @param declaredTermKeys 本次声明的新术语键
     */
    public void checkNoUndefinedTerms(UUID ownerId, UUID objectiveTermId, String text,
                                      Set<String> declaredKeys) {
        String normalizedText = TermNameNormalizer.normalizeV1(text);
        String lowered = normalizedText.toLowerCase(Locale.ROOT);

        for (TermRepository.UnconfirmedName name : terms.listUnconfirmedNames(ownerId)) {
            if (name.termId().equals(objectiveTermId)) {
                continue;
            }
            if (declaredKeys.contains(name.nameKey())) {
                continue;
            }
            // 用归一化后的名字做子串匹配（避免全角/大小写造成的漏检）
            if (lowered.contains(name.nameKey())) {
                throw new ApiException(409, "TERM_UNDEFINED_USED",
                        "讲解里使用了尚未解释的术语「" + name.display() + "」（status="
                                + name.status() + "）：请先入队并解释，或在本段声明它为新术语");
            }
        }
    }
}
