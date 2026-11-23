package com.notesagent.agent.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
 * <p>只负责"把两段文本发出去、把回答文本取回来"。
 * 契约校验、修复循环、fail-closed 决策全在上层——这里不能也不该决定"判定是否通过"。
 */
@Component
@ConditionalOnProperty(name = "llm.enabled", havingValue = "true")
public class DeepSeekClient implements LlmClient {

    private static final Logger log = LoggerFactory.getLogger(DeepSeekClient.class);

    private final LlmProperties props;
    private final ObjectMapper mapper = new ObjectMapper();
    private final RestClient restClient;

    public DeepSeekClient(LlmProperties props) {
        this.props = props;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(props.getTimeoutSeconds()));
        this.restClient = RestClient.builder()
                .baseUrl(props.getBaseUrl())
                .requestFactory(factory)
                .build();
    }

    @Override
    public Completion complete(String systemPrompt, String userPrompt) {
        if (props.getApiKey() == null || props.getApiKey().isBlank()) {
            throw new LlmUnavailableException("LLM_API_KEY 未配置");
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", props.getModel());
        body.put("messages", List.of(
                Map.of("role", "system", "content", systemPrompt),
                Map.of("role", "user", "content", userPrompt)));
        body.put("temperature", 0);
        body.put("stream", false);

        try {
            String raw = restClient.post()
                    .uri("/chat/completions")
                    .header("Authorization", "Bearer " + props.getApiKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);

            JsonNode root = mapper.readTree(raw);
            String text = root.path("choices").path(0).path("message").path("content").asText("");
            int tokensIn = root.path("usage").path("prompt_tokens").asInt(0);
            int tokensOut = root.path("usage").path("completion_tokens").asInt(0);
            String model = root.path("model").asText(props.getModel());

            if (text.isBlank()) {
                throw new LlmUnavailableException("模型返回为空");
            }
            return new Completion(text, tokensIn, tokensOut, model);
        } catch (LlmUnavailableException e) {
            throw e;
        } catch (Exception e) {
            // 任何异常都视为不可用 → 上层 fail-closed。绝不在这里"猜一个结果"
            log.warn("LLM 调用失败: {}", e.getMessage());
            throw new LlmUnavailableException("LLM 调用失败: " + e.getMessage(), e);
        }
    }
}
