package com.notesagent.ask;

import com.notesagent.retrieval.Material;
import com.notesagent.study.FormalNodeMemory;
import java.util.List;
import java.util.UUID;

/**
 * 答疑端口（Python agent 服务）。
 *
 * <p>答疑**不改变学习状态**：它只是回答追问，既不推进也不判定。
 */
public interface AnswerPort {

    record Answer(String answer, List<String> newTerms, String lookupPrerequisite, FormalNodeMemory.Correction correction) {
        public Answer(String answer, List<String> newTerms) {
            this(answer, newTerms, null, null);
        }

        public Answer(String answer, List<String> newTerms, String lookupPrerequisite) {
            this(answer, newTerms, lookupPrerequisite, null);
        }
    }

    record PrerequisiteEvidence(String query, String name, String definition, String status, List<String> relations) {
    }

    record Turn(String role, String text) {
    }

    record Context(String definition, String explanation, List<Turn> history, List<Material> materials,
                   com.notesagent.study.TeachingTask teachingTask, PrerequisiteEvidence prerequisite,
                   FormalNodeMemory.Understanding nodeUnderstanding) {
        public Context(String definition, String explanation, List<Turn> history, List<Material> materials,
                       com.notesagent.study.TeachingTask teachingTask, PrerequisiteEvidence prerequisite) {
            this(definition, explanation, history, materials, teachingTask, prerequisite, null);
        }
    }

    default Answer ask(UUID ownerId, String termName, String question, int remainingBudget,
                       String mode, Context context) {
        return ask(ownerId, termName, question, remainingBudget, mode, context.materials());
    }

    /** 带"参考材料"的答疑（默认忽略材料，实现可按需覆盖）。 */
    default Answer ask(UUID ownerId, String termName, String question, int remainingBudget,
                       String mode, List<Material> materials) {
        return ask(ownerId, termName, question, remainingBudget, mode);
    }

    /** @param mode brief | deep */
    Answer ask(UUID ownerId, String termName, String question, int remainingBudget,
               String mode);
}
