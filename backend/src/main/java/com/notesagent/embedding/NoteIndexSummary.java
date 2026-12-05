package com.notesagent.embedding;

import com.notesagent.auth.AccountModelKeys;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class NoteIndexSummary {
    private record Response(String summary) {}
    private final RestClient client;
    private final String token;
    private final AccountModelKeys accountKeys;

    public NoteIndexSummary(AccountModelKeys accountKeys, @Value("${agent.base-url:http://127.0.0.1:8001}") String baseUrl,
                            @Value("${agent.timeout-seconds:60}") int timeout,
                            @Value("${TEACHING_SCENE_TOKEN:}") String token) {
        this.token = token;
        this.accountKeys = accountKeys;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(timeout));
        client = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }

    public String generate(UUID owner, String title, String text) {
        if (token.isBlank()) throw new IllegalStateException("索引摘要服务未启用");
        var result = client.post().uri("/v1/note-index-summary")
                .headers(headers -> headers.setBearerAuth(token))
                .header("X-Owner-Id", owner.toString())
                .headers(headers -> accountKeys.forward(headers, owner))
                .body(Map.of("title", title, "text", text))
                .retrieve().body(Response.class);
        if (result == null || result.summary() == null || result.summary().isBlank()
                || result.summary().length() > 1800) throw new IllegalStateException("索引摘要无效");
        return result.summary();
    }
}
