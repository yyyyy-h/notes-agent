package com.notesagent.study.teach;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.notesagent.agent.llm.LlmClient;
import com.notesagent.agent.llm.LlmUnavailableException;
import com.notesagent.auth.PasswordHasher;
import com.notesagent.auth.UserRepository;
import com.notesagent.support.PythonWorkflowTestContainer;
import com.notesagent.tenant.TenantContext;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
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
 * 流式讲解的重试路径（R33）。
 *
 * <p>验证：模型第一次用了未声明的已登记术语 → 内核拒绝 → 服务端**自动重写** →
 * 前端只收到重试进度及通过检查的正文。
 *
 * <p>这里直接调同步核心 {@code streamTeachCore}，避免 SSE 与虚拟线程带来的测试复杂度；
 * SSE 适配器只负责把事件转成 HTTP 帧。
 */
@SpringBootTest(properties = "llm.enabled=true")
@AutoConfigureMockMvc
@Import(TeachStreamTest.FakeLlmConfig.class)
class TeachStreamTest {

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
            return new Completion(next, 100, 50, "fake-model");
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
        PythonWorkflowTestContainer.registerProperties(registry);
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
    @Autowired
    private TeachService teachService;

    private UUID ownerId;
    private String token;

    private void login() throws Exception {
        ownerId = UUID.randomUUID();
        String username = "ts_" + UUID.randomUUID().toString().substring(0, 8);
        users.insert(ownerId, username, hasher.hash(PASSWORD));
        MvcResult r = mvc.perform(post("/api/auth/login").contentType(APPLICATION_JSON)
                        .content("{\"username\":\"%s\",\"password\":\"%s\"}".formatted(username, PASSWORD)))
                .andExpect(status().isOk()).andReturn();
        token = objectMapper.readTree(r.getResponse().getContentAsString()).get("token").asText();
    }

    /** 建一个"已入队待解释"的术语。 */
    private String queuedTerm(String name) throws Exception {
        MvcResult r = mvc.perform(post("/api/terms").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON).content("{\"name\":\"%s\"}".formatted(name)))
                .andExpect(status().isOk()).andReturn();
        String id = objectMapper.readTree(r.getResponse().getContentAsString()).get("id").asText();
        mvc.perform(post("/api/queue").header("Authorization", "Bearer " + token)
                .contentType(APPLICATION_JSON).content("{\"termId\":\"%s\"}".formatted(id)))
                .andExpect(status().isOk());
        return id;
    }

    private static String proposal(String explanation) {
        return "{\"explanation\":\"%s\",\"new_terms\":[]}".formatted(explanation);
    }

    @Test
    @DisplayName("第一次用了未声明术语 → 内核拒绝 → 自动重写 → 前端收到 retry 再 done")
    void retriesAfterKernelRejection() throws Exception {
        login();
        queuedTerm("stream_leaked");
        String target = queuedTerm("stream_target");

        // 第一稿：提到了已入队但未声明的 stream_leaked → 会被内核拒
        fakeLlm.replies.add(proposal(
                "This explanation mentions stream_leaked without declaring it, so the kernel must reject it."));
        // 第二稿：合规
        fakeLlm.replies.add(proposal(
                "It solves duplicate processing: repeating a request must not change state twice."));

        List<String> events = new ArrayList<>();
        List<String> payloads = new ArrayList<>();
        int callsBefore = fakeLlm.calls;

        TenantContext.set(ownerId);
        try {
            teachService.streamTeachCore(ownerId, UUID.fromString(target), (name, data) -> {
                events.add(name);
                payloads.add(String.valueOf(data));
            });
        } finally {
            TenantContext.clear();
        }

        assertThat(events).containsExactly("retry", "done");
        assertThat(payloads.getFirst()).doesNotContain("stream_leaked");
        assertThat(payloads.getLast()).contains("explained", "It solves duplicate processing");
        assertThat(fakeLlm.calls - callsBefore).isEqualTo(2);
    }

    @Test
    void usesKnownDeclarationAsAnAnchorWithoutRetry() throws Exception {
        login();
        String known = queuedTerm("上下文窗口");
        mvc.perform(post("/api/terms/" + known + "/explain").header("Authorization", "Bearer " + token)
                .contentType(APPLICATION_JSON).content("""
                        {"text":"模型在一次请求中可以处理的上下文范围。","newTerms":[]}
                        """)).andExpect(status().isOk());
        mvc.perform(post("/api/terms/" + known + "/self-confirm").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        String target = queuedTerm("上下文管理");
        fakeLlm.replies.add("""
                {"explanation":"上下文管理会根据上下文窗口的容量，决定保留哪些消息。",
                 "new_terms":[{"name":"上下文窗口"},{"name":"摘要压缩"}]}
                """);
        List<String> events = new ArrayList<>();
        List<Map<String, Object>> payloads = new ArrayList<>();
        TenantContext.set(ownerId);
        try {
            teachService.streamTeachCore(ownerId, UUID.fromString(target), (name, data) -> {
                events.add(name);
                payloads.add(data);
            });
        } finally {
            TenantContext.clear();
        }
        assertThat(events).containsExactly("done");
        assertThat(payloads.getFirst()).containsEntry("newTerms", List.of("摘要压缩"))
                .containsEntry("newTermCount", 1);
        assertThat(payloads.getFirst().get("explanation").toString()).contains("上下文窗口");
    }

    @Test
    @DisplayName("连续不合规 → 发 error（AGENT_TEACH_FAILED），不硬塞")
    void givesUpAfterRetries() throws Exception {
        login();
        queuedTerm("stream_leaked2");
        String target = queuedTerm("stream_target2");

        for (int i = 0; i < 3; i++) {
            fakeLlm.replies.add(proposal(
                    "Again mentioning stream_leaked2 which is not declared, so it keeps failing."));
        }

        List<String> events = new ArrayList<>();
        List<String> payloads = new ArrayList<>();

        TenantContext.set(ownerId);
        try {
            teachService.streamTeachCore(ownerId, UUID.fromString(target), (name, data) -> {
                events.add(name);
                payloads.add(String.valueOf(data));
            });
        } finally {
            TenantContext.clear();
        }

        assertThat(events).containsExactly("retry", "retry", "error");
        assertThat(payloads).noneMatch(payload -> payload.contains("stream_leaked2"));
        assertThat(payloads.get(payloads.size() - 1)).contains("AGENT_TEACH_FAILED");
    }
}
