package com.notesagent.agent.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notesagent.auth.AccountModelKeys;
import com.notesagent.tenant.TenantContext;
import org.springframework.http.HttpHeaders;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * DeepSeek 实现（走通用 HTTP，不引厂商 SDK）。
 *
 * <p>只负责"把两段文本发出去、把回答取回来"，支持一次性与流式两种模式。
 * 契约校验、修复循环、fail-closed 决策全在上层——这里不能也不该决定"讲解是否合规"。
 */
@Component
@ConditionalOnProperty(name = "llm.enabled", havingValue = "true")
public class DeepSeekClient implements LlmClient {

    private static final Logger log = LoggerFactory.getLogger(DeepSeekClient.class);

    private final LlmProperties props;
    private final AccountModelKeys accountKeys;
    private final ObjectMapper mapper = new ObjectMapper();
    private final RestClient restClient;
    private final HttpClient httpClient;

    public DeepSeekClient(LlmProperties props, AccountModelKeys accountKeys) {
        this.props = props;
        this.accountKeys = accountKeys;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(props.getTimeoutSeconds()));
        this.restClient = RestClient.builder()
                .baseUrl(AccountModelKeys.BASE_URL)
                .requestFactory(factory)
                .build();
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    @Override
    public Completion complete(String systemPrompt, String userPrompt) {
        HttpHeaders modelHeaders = new HttpHeaders();
        accountKeys.forward(modelHeaders, TenantContext.require());
        String model = modelHeaders.getFirst("X-Account-DeepSeek-Model");

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("messages", List.of(
                Map.of("role", "system", "content", systemPrompt),
                Map.of("role", "user", "content", userPrompt)));
        body.put("temperature", 0);
        body.put("stream", false);

        try {
            String raw = restClient.post()
                    .uri("/chat/completions")
                    .header("Authorization", "Bearer " + modelHeaders.getFirst("X-Account-DeepSeek-Key"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);

            JsonNode root = mapper.readTree(raw);
            String text = root.path("choices").path(0).path("message").path("content").asText("");
            int tokensIn = root.path("usage").path("prompt_tokens").asInt(0);
            int tokensOut = root.path("usage").path("completion_tokens").asInt(0);
            String resolvedModel = root.path("model").asText(model);

            if (text.isBlank()) {
                throw new LlmUnavailableException("模型返回为空");
            }
            return new Completion(text, tokensIn, tokensOut, resolvedModel);
        } catch (LlmUnavailableException e) {
            throw e;
        } catch (Exception e) {
            log.warn("LLM 调用失败: {}", e.getMessage());
            throw new LlmUnavailableException("LLM 调用失败: " + e.getMessage(), e);
        }
    }

    @Override
    public void streamComplete(String systemPrompt, String userPrompt, Consumer<String> onDelta) {
        HttpHeaders modelHeaders = new HttpHeaders();
        accountKeys.forward(modelHeaders, TenantContext.require());
        String model = modelHeaders.getFirst("X-Account-DeepSeek-Model");
        try {
            String payload = mapper.writeValueAsString(Map.of(
                    "model", model,
                    "messages", List.of(
                            Map.of("role", "system", "content", systemPrompt),
                            Map.of("role", "user", "content", userPrompt)),
                    "temperature", 0,
                    "stream", true));

            HttpRequest request = HttpRequest
                    .newBuilder(URI.create(AccountModelKeys.BASE_URL + "/chat/completions"))
                    .timeout(Duration.ofSeconds(props.getTimeoutSeconds()))
                    .header("Authorization", "Bearer " + modelHeaders.getFirst("X-Account-DeepSeek-Key"))
                    .header("Content-Type", "application/json")
                    .header("Accept", "text/event-stream")
                    .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                    .build();

            HttpResponse<Stream<String>> response =
                    httpClient.send(request, HttpResponse.BodyHandlers.ofLines());

            if (response.statusCode() != 200) {
                throw new LlmUnavailableException("LLM 流式调用失败: HTTP " + response.statusCode());
            }

            response.body().forEach(line -> {
                if (!line.startsWith("data:")) {
                    return;
                }
                String data = line.substring(5).trim();
                if (data.isEmpty() || "[DONE]".equals(data)) {
                    return;
                }
                try {
                    String delta = mapper.readTree(data)
                            .path("choices").path(0).path("delta").path("content").asText("");
                    if (!delta.isEmpty()) {
                        onDelta.accept(delta);
                    }
                } catch (Exception ignored) {
                    // 单条 chunk 解析失败不影响整体
                }
            });
        } catch (LlmUnavailableException e) {
            throw e;
        } catch (Exception e) {
            log.warn("LLM 流式调用异常: {}", e.getMessage());
            throw new LlmUnavailableException("LLM 流式调用异常: " + e.getMessage(), e);
        }
    }
}
