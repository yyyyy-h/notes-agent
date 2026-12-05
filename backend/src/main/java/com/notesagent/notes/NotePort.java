package com.notesagent.notes;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.UUID;

/**
 * 笔记生成端口（Python `/v1/note`）。
 *
 * <p>一次调用同时产出**笔记正文**和**概念/关系抽取**——
 * 分开调两次既慢又容易不一致。
 */
public interface NotePort {

    record Concept(String name, String definition) {
    }

    record Relation(String from, String to, String type, String why) {
    }

    record ToolRun(UUID callId, int version, long elapsedMs) {
    }

    record Draft(String title, String body, List<Concept> concepts, List<Relation> relations,
                 String promptVersion, String model, ToolRun toolRun, JsonNode usage, JsonNode mindMap) {
        public Draft(String title, String body, List<Concept> concepts, List<Relation> relations,
                     String promptVersion, String model, ToolRun toolRun) {
            this(title, body, concepts, relations, promptVersion, model, toolRun, null, null);
        }
        public Draft(String title, String body, List<Concept> concepts, List<Relation> relations,
                     String promptVersion, String model) {
            this(title, body, concepts, relations, promptVersion, model, null);
        }
    }

    boolean enabled();

    Draft generate(String termName, String explanation, List<String> anchors);

    default Draft generate(UUID operationId, String termName, String explanation, List<String> anchors) {
        return generate(termName, explanation, anchors);
    }

    default Draft generate(UUID ownerId, UUID operationId, String termName, String explanation, List<String> anchors) {
        return generate(operationId, termName, explanation, anchors);
    }
}
