package com.notesagent.study.judge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notesagent.agent.llm.LlmClient;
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
 * 真实判定链路的契约测试（用可编排的假 LLM，避免真花钱/不稳定）。
 *
 * <p>验证四件事：
 * <ol>
 *   <li>合法 JSON 且必过项齐全 → 通过，术语进入 judging，可确认掌握；</li>
 *   <li>模型说"通过"但必过项缺失 → **不信它**，按不通过处理；</li>
 *   <li>输出不合契约 → 修复循环，最终仍不合法 → 阻塞（fail-closed）；</li>
 *   <li>模型不可用 → 阻塞。</li>
 * </ol>
 */
@SpringBootTest(properties = "llm.enabled=true")
@AutoConfigureMockMvc
@Import(LlmJudgeTest.FakeLlmConfig.class)
class LlmJudgeTest {

    /** 可编排的假 LLM：按队列依次返回预设文本。 */
    static class FakeLlm implements LlmClient {
        final Deque<String> replies = new ArrayDeque<>();
        int calls = 0;

        @Override
        public Completion complete(String systemPrompt, String userPrompt) {
            calls++;
            String next = replies.poll();
            if (next == null) {
                throw new com.notesagent.agent.llm.LlmUnavailableException("假模型：没有更多回复");
            }
            if ("__THROW__".equals(next)) {
                throw new com.notesagent.agent.llm.LlmUnavailableException("假模型：不可用");
            }
            return new Completion(next, 10, 5, "fake-model");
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
        String username = "lj_" + UUID.randomUUID().toString().substring(0, 8);
        users.insert(UUID.randomUUID(), username, hasher.hash(PASSWORD));
        MvcResult r = mvc.perform(post("/api/auth/login").contentType(APPLICATION_JSON)
                        .content("{\"username\":\"%s\",\"password\":\"%s\"}".formatted(username, PASSWORD)))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString()).get("token").asText();
    }

    private String preparedTerm(String token, String name) throws Exception {
        MvcResult tr = mvc.perform(post("/api/terms").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON).content("{\"name\":\"%s\"}".formatted(name)))
                .andExpect(status().isOk()).andReturn();
        String id = objectMapper.readTree(tr.getResponse().getContentAsString()).get("id").asText();

        mvc.perform(post("/api/queue").header("Authorization", "Bearer " + token)
                .contentType(APPLICATION_JSON).content("{\"termId\":\"%s\"}".formatted(id)));
        mvc.perform(post("/api/terms/" + id + "/explain").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"text\":\"理解说明\",\"newTerms\":[]}"))
                .andExpect(status().isOk());
        return id;
    }

    private JsonNode restate(String token, String termId, String key) throws Exception {
        MvcResult r = mvc.perform(post("/api/terms/" + termId + "/restatement")
                        .header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"text\":\"它保证同一请求重复执行的效果一致，前提是操作本身可重复\","
                                + "\"idempotencyKey\":\"%s\"}".formatted(key)))
                .andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString());
    }

    private static final String PASS_JSON = """
            {"passed":true,"mandatory_missing":[],"bonus_missing":["B1"],
             "feedback":"机制与边界讲清了，建议补一个自己的例子"}
            """;

    @Test
    @DisplayName("合法判定 → judging → 用户确认 → confirmed（双条件跑通）")
    void fullJudgeAndConfirmFlow() throws Exception {
        String token = login();
        String term = preparedTerm(token, "幂等_flow");

        fakeLlm.replies.add(PASS_JSON);
        JsonNode judged = restate(token, term, "k1");

        assertThat(judged.get("status").asText()).isEqualTo("judging");
        assertThat(judged.get("userActionRequired").asText()).isEqualTo("confirm_mastery");

        mvc.perform(post("/api/terms/" + term + "/confirm")
                        .header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"recitationId\":\"%s\"}".formatted(judged.get("recitationId").asText())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("confirmed"));
    }

    @Test
    @DisplayName("模型说通过但必过项缺失 → 按不通过处理（不盲信）")
    void contradictoryModelOutputTreatedAsFail() throws Exception {
        String token = login();
        String term = preparedTerm(token, "幂等_contradict");

        fakeLlm.replies.add("""
                {"passed":true,"mandatory_missing":["M2"],"bonus_missing":[],"feedback":"没说边界"}
                """);
        JsonNode judged = restate(token, term, "k2");

        assertThat(judged.get("status").asText()).isEqualTo("explained");
        assertThat(judged.get("missingElements").toString()).contains("M2");
    }

    @Test
    @DisplayName("输出不合契约 → 修复循环用尽 → 阻塞（fail-closed）")
    void invalidOutputBlocksAfterRepair() throws Exception {
        String token = login();
        String term = preparedTerm(token, "幂等_invalid");

        fakeLlm.replies.add("我觉得他讲得挺好的");
        fakeLlm.replies.add("{\"passed\":true}");
        fakeLlm.replies.add("还是不是 JSON");

        JsonNode judged = restate(token, term, "k3");
        assertThat(judged.get("status").asText()).isEqualTo("blocked");
        assertThat(fakeLlm.calls).isGreaterThanOrEqualTo(2);
    }

    @Test
    @DisplayName("模型不可用 → 阻塞（绝不猜一个通过）")
    void unavailableModelBlocks() throws Exception {
        String token = login();
        String term = preparedTerm(token, "幂等_down");

        fakeLlm.replies.add("__THROW__");
        JsonNode judged = restate(token, term, "k4");

        assertThat(judged.get("status").asText()).isEqualTo("blocked");
    }
}
