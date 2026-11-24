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

    /** @param mode brief | deep */
    Answer ask(UUID ownerId, String termName, String question, int remainingBudget,
               String mode);
}
