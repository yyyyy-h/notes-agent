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

    public AskService(AnswerPort port, TermRepository terms, TermIntakeService intake,
                      StepRepository steps, BudgetValidator budget) {
        this.port = port;
        this.terms = terms;
        this.intake = intake;
        this.steps = steps;
        this.budget = budget;
    }

    public Map<String, Object> ask(UUID termId, String question) {
        UUID ownerId = TenantContext.require();
        Term term = terms.findById(ownerId, termId)
                .orElseThrow(() -> new ApiException(404, "TERM_NOT_FOUND", "术语不存在"));
        String display = term.names().stream().filter(Term.Name::canonical)
                .findFirst().map(Term.Name::display)
                .orElseThrow(() -> new ApiException(404, "TERM_NOT_FOUND", "术语没有规范名"));

        int used = steps.findOpen(ownerId, termId)
                .map(StepRepository.OpenStep::newTermCount).orElse(0);
        int remaining = Math.max(0, budget.maxNewTermsPerSegment() - used);

        AnswerPort.Answer answer = port.ask(ownerId, display, question, remaining);

        budget.checkBudget(used, answer.newTerms().size());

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
        checkUndeclaredTerms(ownerId, termId, answer.answer(), allowed);

        return Map.of(
                "termId", termId.toString(),
                "status", "answered",
                "answer", answer.answer(),
                "newTerms", introduced);
    }

    private void checkUndeclaredTerms(UUID ownerId, UUID objectiveTermId, String text,
                                      Set<String> allowedKeys) {
        String lowered = text.toLowerCase(Locale.ROOT);
        for (TermRepository.UnconfirmedName name : terms.listUnconfirmedNames(ownerId)) {
            if (name.termId().equals(objectiveTermId) || allowedKeys.contains(name.nameKey())) {
                continue;
            }
            if (lowered.contains(name.nameKey())) {
                throw new ApiException(409, "TERM_UNDEFINED_USED",
                        "答疑里使用了尚未解释的术语「" + name.display() + "」：请先入队并解释，或让它声明为新术语");
            }
        }
    }
}
