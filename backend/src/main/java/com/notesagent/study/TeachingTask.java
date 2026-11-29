package com.notesagent.study;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notesagent.chat.ConversationRepository;
import com.notesagent.terms.TermNameNormalizer;
import java.util.UUID;
import org.springframework.stereotype.Component;

public record TeachingTask(String goal, String why, String focus, String nextUse, JsonNode learningIntent) {
    public TeachingTask(String goal, String why, String focus, String nextUse) {
        this(goal, why, focus, nextUse, null);
    }

    @Component
    public static class Reader {
        private final ConversationRepository conversations;
        private final ObjectMapper mapper;
        private final TeachingSceneBridge teaching;

        public Reader(ConversationRepository conversations, ObjectMapper mapper, TeachingSceneBridge teaching) {
            this.conversations = conversations;
            this.mapper = mapper;
            this.teaching = teaching;
        }

        public TeachingTask find(UUID ownerId, UUID conversationId, String termName) {
            if (conversationId == null) return null;
            return conversations.acceptedPlan(ownerId, conversationId)
                    .map(plan -> read(ownerId, conversationId, teaching.resolvePlan(ownerId, conversationId, plan),
                            termName)).orElse(null);
        }

        private TeachingTask read(UUID ownerId, UUID conversationId, String json, String termName) {
            String key = TermNameNormalizer.key(termName);
            try {
                JsonNode plan = mapper.readTree(json);
                for (JsonNode node : plan.path("nodes")) {
                    String name = node.path("name").asText("");
                    if (!name.isBlank() && TermNameNormalizer.key(name).equals(key)) {
                        return new TeachingTask(field(plan, "goal", 200), field(node, "why", 300),
                                field(node, "focus", 300), field(node, "nextUse", 300),
                                learningIntent(ownerId, conversationId, plan));
                    }
                }
                return null;
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("已采用路径的 JSON 无法读取", e);
            }
        }

        private JsonNode learningIntent(UUID ownerId, UUID conversationId, JsonNode plan) throws JsonProcessingException {
            if (!plan.path("studyHandoffId").isTextual()) return null;
            UUID handoffId;
            try {
                handoffId = UUID.fromString(plan.path("studyHandoffId").asText());
            } catch (IllegalArgumentException ignored) {
                return null;
            }
            var handoff = conversations.studyHandoff(ownerId, conversationId, handoffId);
            return handoff.isPresent() ? mapper.readTree(handoff.get().intentJson()) : null;
        }

        private static String field(JsonNode node, String name, int max) {
            String text = node.path(name).asText("").strip();
            return text.substring(0, text.offsetByCodePoints(0, Math.min(max, text.codePointCount(0, text.length()))));
        }
    }
}
