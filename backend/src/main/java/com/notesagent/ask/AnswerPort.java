package com.notesagent.ask;

import com.fasterxml.jackson.databind.JsonNode;
import com.notesagent.retrieval.Material;
import com.notesagent.study.FormalNodeMemory;
import com.notesagent.study.LearningPreferenceEvidence;
import com.notesagent.study.PrerequisiteReturnPoints;
import java.util.List;
import java.util.UUID;

/**
 * 答疑端口（Python agent 服务）。
 *
 * <p>答疑**不改变学习状态**：它只是回答追问，既不推进也不判定。
 */
public interface AnswerPort {

    record Answer(String answer, List<String> newTerms, String lookupPrerequisite, FormalNodeMemory.Correction correction,
                  String resumeEvidence, LearningPreferenceEvidence.Signal preferenceSignal, ToolRun toolRun, JsonNode usage) {
        public Answer(String answer, List<String> newTerms, String lookupPrerequisite, FormalNodeMemory.Correction correction,
                      String resumeEvidence, LearningPreferenceEvidence.Signal preferenceSignal, ToolRun toolRun) {
            this(answer, newTerms, lookupPrerequisite, correction, resumeEvidence, preferenceSignal, toolRun, null);
        }
        public Answer(String answer, List<String> newTerms, String lookupPrerequisite, FormalNodeMemory.Correction correction,
                      String resumeEvidence, LearningPreferenceEvidence.Signal preferenceSignal) {
            this(answer, newTerms, lookupPrerequisite, correction, resumeEvidence, preferenceSignal, null);
        }
        public Answer(String answer, List<String> newTerms, String lookupPrerequisite, FormalNodeMemory.Correction correction,
                      String resumeEvidence) {
            this(answer, newTerms, lookupPrerequisite, correction, resumeEvidence, null);
        }
        public Answer(String answer, List<String> newTerms, String lookupPrerequisite, FormalNodeMemory.Correction correction) {
            this(answer, newTerms, lookupPrerequisite, correction, null);
        }
        public Answer(String answer, List<String> newTerms) {
            this(answer, newTerms, null, null);
        }

        public Answer(String answer, List<String> newTerms, String lookupPrerequisite) {
            this(answer, newTerms, lookupPrerequisite, null);
        }
    }

    record ToolRun(JsonNode trace, String expandedPrerequisite, boolean graphMatch, List<Material> materials) {}

    record PrerequisiteEvidence(String query, String name, String definition, String status, List<String> relations) {
    }

    record Turn(String role, String text) {
    }

    record Context(String definition, String explanation, List<Turn> history, List<Material> materials,
                   com.notesagent.study.TeachingTask teachingTask, PrerequisiteEvidence prerequisite,
                   FormalNodeMemory.Understanding nodeUnderstanding, PrerequisiteReturnPoints.Point returnPoint,
                   UUID termId) {
        public Context(String definition, String explanation, List<Turn> history, List<Material> materials,
                       com.notesagent.study.TeachingTask teachingTask, PrerequisiteEvidence prerequisite) {
            this(definition, explanation, history, materials, teachingTask, prerequisite, null, null, null);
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
