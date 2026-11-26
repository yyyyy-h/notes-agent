package com.notesagent.ask;

import com.notesagent.api.ApiException;
import com.notesagent.study.BudgetValidator;
import com.notesagent.study.StepRepository;
import com.notesagent.terms.Term;
import com.notesagent.terms.TermIntakeService;
import com.notesagent.terms.TermNameNormalizer;
import com.notesagent.terms.TermRepository;
import com.notesagent.tenant.TenantContext;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * 答疑：学习途中随时追问，**不推进也不判定**。
 *
 * <p>仍然受两条硬规则约束：术语预算、未定义词。所以答疑回答也不是"随便说"。
 */
@Service
public class AskService {

    private final AnswerPort port;
    private final TermRepository terms;
    private final TermIntakeService intake;
    private final StepRepository steps;
    private final BudgetValidator budget;
    private final com.notesagent.retrieval.MaterialService materials;

    public AskService(AnswerPort port, TermRepository terms, TermIntakeService intake,
                      StepRepository steps, BudgetValidator budget,
                        com.notesagent.retrieval.MaterialService materials) {
        this.port = port;
        this.terms = terms;
        this.intake = intake;
        this.steps = steps;
        this.budget = budget;
        this.materials = materials;
    }

    public Map<String, Object> ask(UUID termId, String question, String mode) {
        UUID ownerId = TenantContext.require();
        Term term = terms.findById(ownerId, termId)
                .orElseThrow(() -> new ApiException(404, "TERM_NOT_FOUND", "术语不存在"));
        String display = term.names().stream().filter(Term.Name::canonical)
                .findFirst().map(Term.Name::display)
                .orElseThrow(() -> new ApiException(404, "TERM_NOT_FOUND", "术语没有规范名"));

        int used = steps.findOpen(ownerId, termId)
                .map(StepRepository.OpenStep::newTermCount).orElse(0);
        int remaining = Math.max(0, budget.maxNewTermsPerSegment() - used);

        String normalizedMode = "deep".equals(mode) ? "deep" : "brief";
        var refs = materials.forQuery(question, 3);
        AnswerPort.Answer answer = port.ask(ownerId, display, question, remaining, normalizedMode, refs);

        // 答疑是用户主动追问：预算/未定义词都降级为**警告**，不整段失败
        List<String> warnings = new ArrayList<>();
        int total = used + answer.newTerms().size();
        if (total > budget.maxNewTermsPerSegment()) {
            warnings.add("这段引入了 " + answer.newTerms().size() + " 个新术语，超过每段 "
                    + budget.maxNewTermsPerSegment() + " 个的建议上限");
        }

        // 声明的新术语照常入库并入队（答疑也受规则 3 约束）
        List<String> introduced = new ArrayList<>();
        for (String name : answer.newTerms()) {
            intake.introduce(name, null);
            introduced.add(name);
        }

        // 允许出现的词：① 被学的目标术语 ② 本次声明的新术语 ③ **问题本身提到的术语**
        // ③ 很关键：问"什么是三次握手"，回答里必然出现"三次握手"，
        //    这不是"使用了未解释的术语"，而是"正在解释被问的那个词"。
        Set<String> allowed = new LinkedHashSet<>();
        allowed.add(TermNameNormalizer.key(display));
        for (String name : answer.newTerms()) {
            allowed.add(TermNameNormalizer.key(name));
        }
        String loweredQuestion = question.toLowerCase(Locale.ROOT);
        for (TermRepository.UnconfirmedName name : terms.listUnconfirmedNames(ownerId)) {
            if (loweredQuestion.contains(name.nameKey())) {
                allowed.add(name.nameKey());
            }
        }
        warnings.addAll(undeclaredTerms(ownerId, termId, answer.answer(), allowed));

        return Map.of(
                "termId", termId.toString(),
                "status", "answered",
                "answer", answer.answer(),
                "mode", normalizedMode,
                "newTerms", introduced,
                "warnings", warnings,
                "materials", materials.titles(refs),
                "materialReferences", materials.references(refs));
    }

    /** 收集"用了但没声明"的已登记术语：**返回警告**，不打断回答。 */
    private List<String> undeclaredTerms(UUID ownerId, UUID objectiveTermId, String text,
                                         Set<String> allowedKeys) {
        List<String> out = new ArrayList<>();
        String lowered = text.toLowerCase(Locale.ROOT);
        for (TermRepository.UnconfirmedName name : terms.listUnconfirmedNames(ownerId)) {
            if (name.termId().equals(objectiveTermId) || allowedKeys.contains(name.nameKey())) {
                continue;
            }
            if (lowered.contains(name.nameKey())) {
                out.add("提到了尚未解释的术语「" + name.display() + "」");
            }
        }
        return out;
    }
}
