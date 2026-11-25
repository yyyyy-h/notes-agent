package com.notesagent.ask;

import java.util.List;
import java.util.UUID;

/**
 * 答疑端口（Python agent 服务）。
 *
 * <p>答疑**不改变学习状态**：它只是回答追问，既不推进也不判定。
 */
public interface AnswerPort {

    record Answer(String answer, List<String> newTerms) {
    }

    /** 带"参考材料"的答疑（默认忽略材料，实现可按需覆盖）。 */
    default Answer ask(UUID ownerId, String termName, String question, int remainingBudget,
                       String mode, java.util.List<com.notesagent.retrieval.Material> materials) {
        return ask(ownerId, termName, question, remainingBudget, mode);
    }

    /** @param mode brief | deep */
    Answer ask(UUID ownerId, String termName, String question, int remainingBudget,
               String mode);
}
