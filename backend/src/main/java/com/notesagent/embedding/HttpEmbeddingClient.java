package com.notesagent.embedding;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** 通过 HTTP 调 Python 的 `/v1/embed`（Python 再调 SiliconFlow）。 */
@Component
@ConditionalOnProperty(name = "embedding.enabled", havingValue = "true")
public class HttpEmbeddingClient implements EmbeddingPort {

    private static final Logger log = LoggerFactory.getLogger(HttpEmbeddingClient.class);

    private final RestClient restClient;
    private final ObjectMapper mapper = new ObjectMapper();

    public HttpEmbeddingClient(@Value("${agent.base-url:http://127.0.0.1:8001}") String baseUrl,
                               @Value("${agent.timeout-seconds:60}") int timeoutSeconds) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(timeoutSeconds));
        this.restClient = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }

    @Override
    public boolean enabled() {
        return true;
    }

    @Override
    public java.util.List<Result> embedBatch(java.util.List<String> texts) {
        return embedMany(texts);
    }

    private java.util.List<Result> embedMany(java.util.List<String> texts) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("texts", texts);
        try {
            String raw = restClient.post()
                    .uri("/v1/embed")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);
            JsonNode root = mapper.readTree(raw);
            String model = root.path("model").asText("unknown");
            int dim = root.path("dim").asInt(0);
            java.util.List<Result> out = new java.util.ArrayList<>(texts.size());
            root.path("vectors").forEach(node -> {
                float[] vector = new float[node.size()];
                for (int i = 0; i < vector.length; i++) {
                    vector[i] = (float) node.get(i).asDouble();
                }
                out.add(new Result(vector, model, dim));
            });
            return out;
        } catch (Exception e) {
            throw new IllegalStateException("批量嵌入失败：" + e.getMessage(), e);
        }
    }

    @Override
    public Result embed(String text) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("texts", List.of(text));
        try {
            String raw = restClient.post()
                    .uri("/v1/embed")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);
            JsonNode root = mapper.readTree(raw);
            JsonNode vectorNode = root.path("vectors").path(0);
            float[] vector = new float[vectorNode.size()];
            for (int i = 0; i < vector.length; i++) {
                vector[i] = (float) vectorNode.get(i).asDouble();
            }
            return new Result(vector, root.path("model").asText("unknown"), root.path("dim").asInt(vector.length));
        } catch (Exception e) {
            log.warn("嵌入调用失败: {}", e.getMessage());
            throw new IllegalStateException("嵌入服务不可用：" + e.getMessage(), e);
        }
    }
}
