package com.notesagent.study;

import com.notesagent.auth.AccountModelKeys;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notesagent.api.ApiException;
import com.notesagent.tenant.TenantContext;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/** Authenticated gateway to the Python workflow. */
@Component
public class StudyWorkflowClient {
    private static final String PREFIX = "/internal/teaching/workflow";
    private static final ParameterizedTypeReference<Map<String, Object>> RESULT = new ParameterizedTypeReference<>() {};

    private final boolean configured;
    private final boolean judgeEnabled;
    private final RestClient client;
    private final RestClient judgeClient;
    private final ObjectMapper mapper;

    private record Restatement(String text, String idempotencyKey, UUID sessionId, boolean judgeEnabled) {
    }

    private record Change(UUID sessionId, String reason) {
    }

    private final AccountModelKeys accountKeys;

    public StudyWorkflowClient(AccountModelKeys accountKeys, @Value("${agent.base-url}") String baseUrl,
                               @Value("${TEACHING_SCENE_TOKEN:}") String token,
                               @Value("${llm.enabled:false}") boolean judgeEnabled,
                               @Value("${llm.timeout-seconds:60}") int judgeTimeout,
                               ObjectMapper mapper) {
        this.accountKeys = accountKeys;
        this.configured = !token.isBlank();
        this.judgeEnabled = judgeEnabled;
        this.mapper = mapper;
        client = createClient(baseUrl, token, Duration.ofSeconds(8));
        judgeClient = createClient(baseUrl, token, Duration.ofSeconds(3L * judgeTimeout + 8));
    }

    private static RestClient createClient(String baseUrl, String token, Duration timeout) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(timeout);
        return RestClient.builder().baseUrl(baseUrl).requestFactory(factory)
                .defaultHeaders(headers -> headers.setBearerAuth(token)).build();
    }

    public Map<String, Object> start(UUID target) {
        return request(client, HttpMethod.POST, "/sessions/start/{target}", null, target);
    }

    public Map<String, Object> get(UUID session) {
        return request(client, HttpMethod.GET, "/sessions/{session}", null, session);
    }

    public Map<String, Object> next(UUID session) {
        return request(client, HttpMethod.POST, "/sessions/{session}/next", null, session);
    }

    public void adopt(UUID conversation, UUID version, UUID session) {
        request(client, HttpMethod.PUT, "/adoptions/{conversation}/{version}/{session}", null,
                conversation, version, session);
    }

    public Map<String, Object> restate(UUID term, UUID session, String text, String key) {
        return request(judgeClient, HttpMethod.POST, "/terms/{term}/restatement",
                new Restatement(text, key, session, judgeEnabled), term);
    }

    public Map<String, Object> confirm(UUID term, UUID recitation) {
        return request(client, HttpMethod.POST, "/terms/{term}/confirm/{recitation}", null, term, recitation);
    }

    public Map<String, Object> change(UUID term, String action, UUID session, String reason) {
        return request(client, HttpMethod.POST, "/terms/{term}/state/{action}", new Change(session, reason), term, action);
    }

    private Map<String, Object> request(RestClient transport, HttpMethod method, String path, Object body,
                                        Object... variables) {
        if (!configured) throw unavailable();
        try {
            var request = transport.method(method).uri(PREFIX + path, variables)
                    .header("X-Owner-Id", TenantContext.require().toString());
            if (transport == judgeClient) request.headers(headers -> accountKeys.forward(headers, TenantContext.require()));
            if (body != null) request.body(body);
            var response = request.retrieve();
            if (method == HttpMethod.PUT) {
                response.toBodilessEntity();
                return Map.of();
            }
            var result = response.body(RESULT);
            if (result != null) return result;
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            if (status == 400 || status == 404 || status == 409) {
                try {
                    var error = mapper.readTree(e.getResponseBodyAsString());
                    if (error.hasNonNull("code") && error.hasNonNull("message")) {
                        throw new ApiException(status, error.path("code").asText(), error.path("message").asText());
                    }
                } catch (JsonProcessingException ignored) {
                    // A non-contract response is treated as an unavailable workflow.
                }
            }
        } catch (RestClientException ignored) {
            // The client can retry. The gateway never attempts the same write locally.
        }
        throw unavailable();
    }

    private static ApiException unavailable() {
        return new ApiException(503, "WORKFLOW_UNAVAILABLE", "教学流程暂不可用，请稍后重试");
    }
}
