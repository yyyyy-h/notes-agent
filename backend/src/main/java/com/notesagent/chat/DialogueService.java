package com.notesagent.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notesagent.api.ApiException;
import com.notesagent.tenant.TenantContext;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/** Java gateway for the Python conversational planner and node agent. */
@Service
public class DialogueService {
    private final ConversationRepository conversations;
    private final ObjectMapper mapper;
    private final RestClient client;
    private final boolean enabled;

    public DialogueService(ConversationRepository conversations, ObjectMapper mapper,
                           @Value("${agent.enabled:false}") boolean enabled,
                           @Value("${agent.base-url}") String baseUrl,
                           @Value("${agent.timeout-seconds:60}") int timeout,
                           @Value("${TEACHING_SCENE_TOKEN:}") String token) {
        this.conversations = conversations;
        this.mapper = mapper;
        this.enabled = enabled && !token.isBlank();
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(timeout * 6L + 10));
        client = RestClient.builder().baseUrl(baseUrl).requestFactory(factory)
                .defaultHeaders(headers -> headers.setBearerAuth(token)).build();
    }

    public Map<String, String> respond(UUID conversation, String text) {
        UUID owner = TenantContext.require();
        if (!enabled) throw unavailable();
        List<ConversationRepository.Message> messages = List.of();
        if (conversation != null) {
            conversations.title(owner, conversation)
                    .orElseThrow(() -> new ApiException(404, "CONVERSATION_NOT_FOUND", "对话不存在"));
            messages = conversations.messages(owner, conversation, 24);
        }
        var body = new LinkedHashMap<String, Object>();
        UUID requestId = UUID.randomUUID();
        body.put("requestId", requestId);
        body.put("conversationId", conversation);
        body.put("text", text);
        List<ConversationRepository.Message> currentTopic = messages;
        boolean foundNodeBoundary = false;
        for (var message : messages.reversed()) {
            if (message.meta() == null || !("agent".equals(message.role()) || "plan".equals(message.role()))) continue;
            try {
                JsonNode meta = mapper.readTree(message.meta());
                if ("plan".equals(message.role()) && "done".equals(meta.path("state").asText())) {
                    if (!foundNodeBoundary) currentTopic = messages.subList(messages.indexOf(message) + 1, messages.size());
                    break;
                }
                JsonNode previous = meta.path("discussion");
                if (!body.containsKey("previous") && "agent".equals(message.role()) && previous.isObject()) {
                    body.put("previous", previous);
                    if (meta.path("nodeContext").isObject()) body.put("nodeContext", meta.path("nodeContext"));
                }
                if (!foundNodeBoundary && "agent".equals(message.role()) && meta.path("resetNode").asBoolean()) {
                    currentTopic = messages.subList(messages.indexOf(message), messages.size());
                    foundNodeBoundary = true;
                }
            } catch (com.fasterxml.jackson.core.JsonProcessingException ignored) {
                // Historical metadata is optional.
            }
        }
        List<Map<String, String>> recent = new ArrayList<>();
        for (var message : currentTopic) {
            if (("you".equals(message.role()) || "agent".equals(message.role())) && !message.content().isBlank()) {
                recent.add(Map.of("role", message.role(), "text", limit(message.content(), 800)));
            }
        }
        if (!recent.isEmpty() && recent.getLast().get("role").equals("you")
                && recent.getLast().get("text").equals(limit(text, 800))) {
            recent.removeLast();
        }
        body.put("recent", recent.subList(Math.max(0, recent.size() - 8), recent.size()));
        JsonNode response;
        try {
            response = client.post().uri("/internal/teaching/dialogue")
                    .header("X-Owner-Id", owner.toString()).body(body).retrieve().body(JsonNode.class);
        } catch (RestClientException e) {
            throw new ApiException(503, "DIALOGUE_UNAVAILABLE", "对话服务暂时不可用，请稍后重试（请求 " + requestId + "）");
        }
        if (response == null) throw unavailable();
        if ("study".equals(response.path("action").asText())) {
            String goal = response.path("goal").asText("");
            if (!goal.isBlank()) return Map.of("action", "study", "goal", limit(goal, 200), "requestId", requestId.toString());
        }
        if (!"reply".equals(response.path("action").asText())) throw unavailable();
        String answer = response.path("answer").asText("");
        JsonNode discussion = response.path("discussion");
        if (answer.isBlank() || !discussion.isObject()) throw unavailable();
        if (conversation != null) {
            var meta = mapper.createObjectNode().put("dialogueRequestId", requestId.toString());
            meta.set("discussion", discussion);
            if (response.path("nodeContext").isObject()) meta.set("nodeContext", response.path("nodeContext"));
            if (response.path("resetNode").asBoolean()) meta.put("resetNode", true);
            conversations.appendMessage(owner, conversation, UUID.randomUUID(), "agent", answer,
                    meta.toString());
        }
        return Map.of("action", "reply", "answer", answer, "requestId", requestId.toString());
    }

    public JsonNode trace(UUID requestId) {
        UUID owner = TenantContext.require();
        if (!enabled) throw unavailable();
        try {
            return client.get().uri("/internal/teaching/dialogue/traces/{request}", requestId)
                    .header("X-Owner-Id", owner.toString()).retrieve().body(JsonNode.class);
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) {
                throw new ApiException(404, "DIALOGUE_TRACE_NOT_FOUND", "对话调用记录不存在");
            }
            throw unavailable();
        } catch (RestClientException e) {
            throw unavailable();
        }
    }

    private static String limit(String value, int max) {
        return value.substring(0, value.offsetByCodePoints(0, Math.min(max, value.codePointCount(0, value.length()))));
    }

    private static ApiException unavailable() {
        return new ApiException(503, "DIALOGUE_UNAVAILABLE", "对话服务暂时不可用，请稍后重试");
    }
}
