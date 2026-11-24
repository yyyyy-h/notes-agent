package com.notesagent.study.teach;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notesagent.agent.llm.LlmClient;
import com.notesagent.agent.llm.LlmUnavailableException;
import com.notesagent.auth.PasswordHasher;
import com.notesagent.auth.UserRepository;
import com.notesagent.support.PostgresTestContainer;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * "让 Agent 讲解"的端到端测试（假模型，避免真花钱）。
 *
 * <p>验证：
 * <ol>
 *   <li>Agent 讲解能生成并落库，术语从 queued → explained；</li>
 *   <li>模型第一次用了未解释的术语 → 内核拒绝 → **带原因重试**后成功（证明内核是真的在拦）；</li>
 *   <li>模型一直不合规 → 409 AGENT_TEACH_FAILED（不硬塞）。</li>
 * </ol>
 */
@SpringBootTest(properties = "llm.enabled=true")
@AutoConfigureMockMvc
@Import(TeachTest.FakeLlmConfig.class)
class TeachTest {

    static class FakeLlm implements LlmClient {
        final Deque<String> replies = new ArrayDeque<>();
        int calls = 0;

        @Override
        public Completion complete(String systemPrompt, String userPrompt) {
            calls++;
            String next = replies.poll();
            if (next == null) {
                throw new LlmUnavailableException("假模型：没有更多回复");
            }
            return new Completion(next, 100, 50, "fake-proposer");
        }
    }

    @TestConfiguration
    static class FakeLlmConfig {
        @Bean
        @Primary
        FakeLlm fakeLlm() {
            return new FakeLlm();
        }
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        PostgresTestContainer.registerProperties(registry);
    }

    private static final String PASSWORD = "correct-horse-1";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private UserRepository users;
    @Autowired
    private PasswordHasher hasher;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private FakeLlm fakeLlm;


    private String login() throws Exception {
        String username = "tc_" + UUID.randomUUID().toString().substring(0, 8);
        users.insert(UUID.randomUUID(), username, hasher.hash(PASSWORD));
        MvcResult r = mvc.perform(post("/api/auth/login").contentType(APPLICATION_JSON)
                        .content("{\"username\":\"%s\",\"password\":\"%s\"}".formatted(username, PASSWORD)))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString()).get("token").asText();
    }

    private String queuedTerm(String token, String name) throws Exception {
        MvcResult r = mvc.perform(post("/api/terms").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON).content("{\"name\":\"%s\"}".formatted(name)))
                .andExpect(status().isOk()).andReturn();
        String id = objectMapper.readTree(r.getResponse().getContentAsString()).get("id").asText();
        mvc.perform(post("/api/queue").header("Authorization", "Bearer " + token)
                .contentType(APPLICATION_JSON).content("{\"termId\":\"%s\"}".formatted(id)));
        return id;
    }

    private static String proposal(String explanation, String... newTerms) {
        StringBuilder arr = new StringBuilder("[");
        for (int i = 0; i < newTerms.length; i++) {
            if (i > 0) {
                arr.append(',');
            }
            arr.append("{\"name\":\"").append(newTerms[i]).append("\"}");
        }
        arr.append(']');
        return "{\"explanation\":\"%s\",\"new_terms\":%s}".formatted(explanation, arr);
    }

    @Test
    @DisplayName("Agent 生成讲解 → 落库 → 术语进入 explained")
    void agentTeaches() throws Exception {
        String token = login();
        String term = queuedTerm(token, "agent_demo");

        fakeLlm.replies.add(proposal(
                "It solves the problem of duplicate processing caused by retries: "
                        + "repeating the same request must not change the state twice.",
                "safe_retry"));

        mvc.perform(post("/api/terms/" + term + "/teach").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("explained"))
                .andExpect(jsonPath("$.explanation").isNotEmpty())
                .andExpect(jsonPath("$.agentAttempts").value(1));
    }

    @Test
    @DisplayName("模型用了未解释的术语 → 内核拒绝 → 带原因重试后成功")
    void kernelRejectionTriggersRetry() throws Exception {
        String token = login();
        String leaked = queuedTerm(token, "leaked_term"); // 未确认、会出现在讲解里
        String term = queuedTerm(token, "agent_retry");

        // 第一次：讲解里出现 leaked_term 但没声明 → 内核拒绝
        fakeLlm.replies.add(proposal(
                "This explanation mentions leaked_term without declaring it, so the kernel must reject it."));
        // 第二次：合规
        fakeLlm.replies.add(proposal(
                "It solves duplicate processing: repeating a request must not change state twice."));

        MvcResult r = mvc.perform(post("/api/terms/" + term + "/teach")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode body = objectMapper.readTree(r.getResponse().getContentAsString());
        assertThat(body.get("agentAttempts").asInt()).isEqualTo(2);
        assertThat(fakeLlm.calls).isEqualTo(2);
        assertThat(leaked).isNotBlank();
    }

    @Test
    @DisplayName("模型持续不合规 → 409 AGENT_TEACH_FAILED，不硬塞")
    void persistentViolationFails() throws Exception {
        String token = login();
        queuedTerm(token, "blocked_term");
        String term = queuedTerm(token, "agent_fail");

        for (int i = 0; i < 3; i++) {
            fakeLlm.replies.add(proposal(
                    "Again mentioning blocked_term which is not declared, so it keeps failing."));
        }

        mvc.perform(post("/api/terms/" + term + "/teach").header("Authorization", "Bearer " + token))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("AGENT_TEACH_FAILED"));
    }

}
