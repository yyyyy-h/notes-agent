package com.notesagent.ask;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notesagent.api.ApiException;
import com.notesagent.study.FormalNodeMemory;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/** 通过 HTTP 调 Python 的 `/v1/ask`。 */
@Component
@ConditionalOnProperty(name = "agent.enabled", havingValue = "true")
public class HttpAnswerClient implements AnswerPort {

    private static final Logger log = LoggerFactory.getLogger(HttpAnswerClient.class);

    private final RestClient restClient;
    private final ObjectMapper mapper = new ObjectMapper();

    public HttpAnswerClient(@Value("${agent.base-url:http://127.0.0.1:8001}") String baseUrl,
                            @Value("${agent.timeout-seconds:60}") int timeoutSeconds) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(timeoutSeconds));
        this.restClient = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }

    @Override
    public Answer ask(UUID ownerId, String termName, String question, int remainingBudget,
                      String mode) {
        return ask(ownerId, termName, question, remainingBudget, mode, java.util.List.of());
    }

    @Override
    public Answer ask(UUID ownerId, String termName, String question, int remainingBudget,
                      String mode, java.util.List<com.notesagent.retrieval.Material> materials) {
        return ask(ownerId, termName, question, remainingBudget, mode,
                new Context(null, null, List.of(), materials, null, null));
    }

    @Override
    public Answer ask(UUID ownerId, String termName, String question, int remainingBudget,
                      String mode, Context context) {
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("term", context.definition() == null ? Map.of("name", termName)
                : Map.of("name", termName, "definition", context.definition()));
        facts.put("question", question);
        if (context.explanation() != null) {
            facts.put("explanation", context.explanation());
            var diagram = com.notesagent.study.TeachingDiagram.fromExplanation(context.explanation());
            if (diagram != null) facts.put("mechanism_steps", diagram.mechanismSteps());
        }
        if (!context.history().isEmpty()) {
            facts.put("recent_turns", context.history());
        }
        if (context.teachingTask() != null) {
            facts.put("teaching_task", context.teachingTask());
        }
        if (context.prerequisite() != null) {
            facts.put("prerequisite_evidence", context.prerequisite());
        }
        if (context.nodeUnderstanding() != null) facts.put("node_understanding", context.nodeUnderstanding());
        var materials = context.materials();
        if (materials != null && !materials.isEmpty()) {
            facts.put("materials", materials.stream()
                    .map(m -> Map.of("source", m.source(), "text", m.text(),
                            "score", m.score()))
                    .toList());
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("request_id", UUID.randomUUID().toString());
        body.put("role", "ask");
        body.put("locale", "zh-CN");
        body.put("facts", facts);
        body.put("constraints", Map.of(
                "max_new_terms", Math.max(0, remainingBudget),
                "style", "deep".equals(mode) ? "deep" : "minimal"));

        try {
            String raw = restClient.post()
                    .uri("/v1/ask")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);

            JsonNode root = mapper.readTree(raw);
            if (!"ok".equals(root.path("status").asText())) {
                throw new ApiException(503, "AGENT_ASK_FAILED",
                        "答疑服务未返回结果：" + root.path("error").path("message").asText());
            }
            JsonNode payload = root.path("payload");
            List<String> newTerms = new ArrayList<>();
            payload.path("new_terms").forEach(n -> newTerms.add(n.path("name").asText()));
            JsonNode learned = payload.path("node_correction");
            var correction = learned.isObject() ? new FormalNodeMemory.Correction(
                    learned.path("evidence").asText(""), learned.path("understood").asText(""),
                    learned.path("blocker").asText("")) : null;
            return new Answer(payload.path("answer").asText(""), newTerms,
                    payload.path("lookup_prerequisite").asText(null), correction);
        } catch (ApiException e) {
            throw e;
        } catch (RestClientResponseException e) {
            log.warn("答疑服务返回 HTTP {}", e.getStatusCode().value());
            throw new ApiException(503, "AGENT_UNAVAILABLE", "答疑服务暂时无法处理这次请求，请重试");
        } catch (Exception e) {
            log.warn("答疑服务调用失败: {}", e.getClass().getSimpleName());
            throw new ApiException(503, "AGENT_UNAVAILABLE", "答疑服务暂时不可用，请重试");
        }
    }
}
