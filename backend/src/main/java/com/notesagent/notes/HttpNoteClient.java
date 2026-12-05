package com.notesagent.notes;

import com.notesagent.auth.AccountModelKeys;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** 通过 HTTP 调 Python 的 `/v1/note`。 */
@Component
@ConditionalOnProperty(name = "agent.enabled", havingValue = "true")
public class HttpNoteClient implements NotePort {

    private static final Logger log = LoggerFactory.getLogger(HttpNoteClient.class);

    private final RestClient restClient;
    private final String gatewayToken;
    private final ObjectMapper mapper = new ObjectMapper();

    private final AccountModelKeys accountKeys;

    public HttpNoteClient(AccountModelKeys accountKeys, @Value("${agent.base-url:http://127.0.0.1:8001}") String baseUrl,
                          @Value("${agent.timeout-seconds:60}") int timeoutSeconds,
                          @Value("${TEACHING_SCENE_TOKEN:}") String gatewayToken) {
        this.accountKeys = accountKeys;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(timeoutSeconds));
        this.restClient = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
        this.gatewayToken = gatewayToken;
    }

    @Override
    public boolean enabled() {
        return true;
    }

    @Override
    public Draft generate(String termName, String explanation, List<String> anchors) {
        return generate(UUID.randomUUID(), termName, explanation, anchors);
    }

    @Override
    public Draft generate(UUID operationId, String termName, String explanation, List<String> anchors) {
        return generate(TenantContext.require(), operationId, termName, explanation, anchors);
    }

    @Override
    public Draft generate(UUID ownerId, UUID operationId, String termName, String explanation, List<String> anchors) {
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("term", Map.of("name", termName));
        facts.put("explanation", explanation);
        facts.put("include_mind_map", true);
        facts.put("anchors", anchors.stream()
                .map(n -> Map.of("name", n, "status", "confirmed")).toList());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("request_id", operationId.toString());
        body.put("role", "note");
        body.put("locale", "zh-CN");
        body.put("facts", facts);
        body.put("constraints", Map.of());

        try {
            String raw = restClient.post()
                    .uri("/v1/note")
                    .headers(headers -> headers.setBearerAuth(gatewayToken))
                    .header("X-Owner-Id", ownerId.toString())
                    .headers(headers -> accountKeys.forward(headers, ownerId))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);
            JsonNode root = mapper.readTree(raw);
            if (!operationId.toString().equals(root.path("request_id").asText())
                    || !"ok".equals(root.path("status").asText())) {
                throw new IllegalStateException("笔记生成未返回本次操作的有效结果");
            }
            JsonNode trace = root.path("tool_trace");
            if (!"prepare_note_draft".equals(trace.path("tool").asText())
                    || !"ok".equals(trace.path("status").asText())
                    || trace.path("version").asInt() < 1
                    || !trace.path("used").asBoolean()
                    || trace.path("elapsedMs").asLong(-1) < 0) {
                throw new IllegalStateException("笔记草稿工具记录无效");
            }
            var toolRun = new ToolRun(UUID.fromString(trace.path("callId").asText()),
                    trace.path("version").asInt(), trace.path("elapsedMs").asLong());
            JsonNode payload = root.path("payload");
            List<Concept> concepts = new ArrayList<>();
            payload.path("concepts").forEach(c -> concepts.add(
                    new Concept(c.path("name").asText(""), c.path("definition").asText(null))));
            List<Relation> relations = new ArrayList<>();
            payload.path("relations").forEach(r -> relations.add(new Relation(
                    r.path("from").asText(""), r.path("to").asText(""),
                    r.path("type").asText(""), r.path("why").asText(null))));
            return new Draft(
                    payload.path("title").asText(""),
                    payload.path("body").asText(""),
                    concepts, relations,
                    root.path("trace").path("prompt_version").asText("note-system-v1"),
                    root.path("trace").path("model").asText("unknown"),
                    toolRun, root.path("model_calls"), payload.path("mindMap"));
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            log.warn("笔记生成失败，operationId={}，error={}", operationId, e.getClass().getSimpleName());
            throw new ApiException(503, "NOTE_GENERATION_FAILED", "笔记草稿未生成，可以从原消息重试。");
        }
    }
}
