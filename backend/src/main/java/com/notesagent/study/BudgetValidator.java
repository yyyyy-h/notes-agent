package com.notesagent.study;

import com.notesagent.api.ApiException;
import com.notesagent.terms.TermNameNormalizer;
import com.notesagent.terms.TermRepository;
import java.util.ArrayList;
import java.util.Comparator;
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
 * <p>第 2 条用**最长匹配**（长名字优先占位）：
 * 如果文本里出现"重试机制"，而"重试机制"本身也登记过，就不再因为包含"重试"而报错。
 * 这修掉了纯子串匹配最常见的误伤。
 *
 * <p>已知限制：同义改写扫不到（1D §3.4 / C3 记录的残余风险）。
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
     * 未定义词扫描（最长匹配）。
     *
     * @param objectiveTermId 当前正在讲解的术语（它自身当然会出现在文本里）
     * @param declaredTermKeys 本次声明的新术语键
     */
    public void checkNoUndefinedTerms(UUID ownerId, UUID objectiveTermId, String text,
                                      Set<String> declaredKeys) {
        String lowered = TermNameNormalizer.normalizeV1(text).toLowerCase(Locale.ROOT);
        if (lowered.isEmpty()) {
            return;
        }

        List<TermRepository.UnconfirmedName> hits = new ArrayList<>();
        for (TermRepository.UnconfirmedName n : terms.listAllNames(ownerId)) {
            if (lowered.contains(n.nameKey())) {
                hits.add(n);
            }
        }
        if (hits.isEmpty()) {
            return;
        }
        // 长名字优先占位：避免"重试机制"被拆成"重试"而误报
        hits.sort(Comparator
                .comparingInt((TermRepository.UnconfirmedName n) -> n.nameKey().length())
                .reversed());

        boolean[] covered = new boolean[lowered.length()];
        List<String> undefined = new ArrayList<>();
        for (TermRepository.UnconfirmedName name : hits) {
            boolean exempt = name.termId().equals(objectiveTermId)
                    || declaredKeys.contains(name.nameKey())
                    || "confirmed".equals(name.status())
                    || "declared_known".equals(name.status());

            int from = 0;
            boolean report = false;
            while (true) {
                int idx = lowered.indexOf(name.nameKey(), from);
                if (idx < 0) {
                    break;
                }
                int end = idx + name.nameKey().length();
                boolean alreadyCovered = allCovered(covered, idx, end);
                if (!alreadyCovered && !exempt) {
                    report = true;
                }
                markCovered(covered, idx, end);
                from = end;
            }
            if (report) undefined.add("「" + name.display() + "」");
        }
        if (!undefined.isEmpty()) {
            throw new ApiException(409, "TERM_UNDEFINED_USED",
                    "讲解里使用了尚未解释的术语" + String.join("、", undefined)
                            + "：请用常用词说明，或在本段预算内声明并解释必要的术语");
        }
    }

    private static boolean allCovered(boolean[] covered, int from, int to) {
        for (int i = from; i < to; i++) {
            if (!covered[i]) {
                return false;
            }
        }
        return true;
    }

    private static void markCovered(boolean[] covered, int from, int to) {
        for (int i = from; i < to && i < covered.length; i++) {
            covered[i] = true;
        }
    }
}
