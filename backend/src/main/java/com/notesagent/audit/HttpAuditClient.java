package com.notesagent.audit;

import com.notesagent.auth.AccountModelKeys;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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

/** 通过 HTTP 调 Python 的 `/v1/audit`。 */
@Component
@ConditionalOnProperty(name = "agent.enabled", havingValue = "true")
public class HttpAuditClient implements AuditPort {

    private static final Logger log = LoggerFactory.getLogger(HttpAuditClient.class);

    private final RestClient restClient;
    private final ObjectMapper mapper = new ObjectMapper();

    private final AccountModelKeys accountKeys;

    public HttpAuditClient(AccountModelKeys accountKeys, @Value("${agent.base-url:http://127.0.0.1:8001}") String baseUrl,
                           @Value("${agent.timeout-seconds:60}") int timeoutSeconds) {
        this.accountKeys = accountKeys;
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
    public List<Suspected> audit(UUID ownerId, String termName, List<String> knownTerms,
                                 List<String> declaredTerms, String explanation) {
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("term", Map.of("name", termName));
        facts.put("anchors", knownTerms.stream()
                .map(n -> Map.of("name", n, "status", "confirmed")).toList());
        facts.put("declared_terms", declaredTerms);
        facts.put("audit_text", explanation);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("request_id", UUID.randomUUID().toString());
        body.put("role", "audit");
        body.put("locale", "zh-CN");
        body.put("facts", facts);
        body.put("constraints", Map.of());

        try {
            String raw = restClient.post()
                    .uri("/v1/audit")
                    .headers(headers -> accountKeys.forward(headers, ownerId))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);
            JsonNode root = mapper.readTree(raw);
            if (!"ok".equals(root.path("status").asText())) {
                return List.of();
            }
            List<Suspected> out = new ArrayList<>();
            root.path("payload").path("suspected").forEach(n ->
                    out.add(new Suspected(n.path("name").asText(), n.path("why").asText(""))));
            return out;
        } catch (Exception e) {
            log.warn("术语审计失败（不影响讲解）: {}", e.getMessage());
            return List.of();
        }
    }
}
