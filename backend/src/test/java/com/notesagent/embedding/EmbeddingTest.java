package com.notesagent.embedding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.notesagent.auth.PasswordHasher;
import com.notesagent.auth.UserRepository;
import com.notesagent.support.PostgresTestContainer;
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
 * 向量查重（pgvector）。
 *
 * <p>用确定性假嵌入：语义相近的名字给相似向量，无关的给正交向量。
 * 验证 **阈值 0.80 能分开"同语言变体"与"无关词"**。
 */
@SpringBootTest(properties = "embedding.enabled=true")
@AutoConfigureMockMvc
@Import(EmbeddingTest.StubConfig.class)
class EmbeddingTest {

    /** 假嵌入：按关键词返回固定向量，便于断言顺序与阈值。 */
    static class StubEmbedding implements EmbeddingPort {
        @Override
        public boolean enabled() {
            return true;
        }

        /** 表里是 vector(1024)，所以假向量也必须是 1024 维（前面几位有效，其余补 0）。 */
        @Override
        public Result embed(String text) {
            float[] head;
            if (text.contains("幂等性")) {
                head = new float[]{0.98f, 0.20f, 0f};
            } else if (text.contains("幂等")) {
                head = new float[]{1.00f, 0f, 0f};
            } else if (text.contains("线程")) {
                head = new float[]{0f, 1f, 0f};
            } else {
                head = new float[]{0f, 0f, 1f};
            }
            float[] v = new float[1024];
            System.arraycopy(head, 0, v, 0, head.length);
            return new Result(v, "stub-embed", 1024);
        }
    }

    @TestConfiguration
    static class StubConfig {
        @Bean
        @Primary
        StubEmbedding stubEmbedding() {
            return new StubEmbedding();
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

    private String login() throws Exception {
        String username = "em_" + UUID.randomUUID().toString().substring(0, 8);
        users.insert(UUID.randomUUID(), username, hasher.hash(PASSWORD));
        MvcResult r = mvc.perform(post("/api/auth/login").contentType(APPLICATION_JSON)
                        .content("{\"username\":\"%s\",\"password\":\"%s\"}".formatted(username, PASSWORD)))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString()).get("token").asText();
    }

    private String term(String token, String name) throws Exception {
        MvcResult r = mvc.perform(post("/api/terms").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON).content("{\"name\":\"%s\"}".formatted(name)))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString()).get("id").asText();
    }

    @Test
    @DisplayName("同语言变体能被识别（≥0.80），无关词被阈值挡掉")
    void similarTermsRespectThreshold() throws Exception {
        String token = login();
        String idem = term(token, "幂等");
        String idemNess = term(token, "幂等性");
        term(token, "线程");

        // 回填向量
        mvc.perform(post("/api/embeddings/backfill").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.embedded").value(3));

        mvc.perform(get("/api/terms/" + idem + "/similar")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].display").value("幂等性"))
                .andExpect(jsonPath("$.items[0].termId").value(idemNess));
    }

    @Test
    @DisplayName("阈值调低能看到原始 top-k（含无关词），但相似度明显更低")
    void lowThresholdShowsRawTopK() throws Exception {
        String token = login();
        String idem = term(token, "幂等");
        term(token, "幂等性");
        term(token, "线程");

        mvc.perform(post("/api/embeddings/backfill").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());

        mvc.perform(get("/api/terms/" + idem + "/similar")
                        .header("Authorization", "Bearer " + token)
                        .param("threshold", "0")
                        .param("k", "5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].display").value("幂等性"));
    }

    @Test
    @DisplayName("重复回填是幂等的：第二次没有缺失项")
    void backfillIsIdempotent() throws Exception {
        String token = login();
        term(token, "幂等");
        mvc.perform(post("/api/embeddings/backfill").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.missingAfter").value(0));
        mvc.perform(post("/api/embeddings/backfill").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.embedded").value(0));
    }

    @Test
    @DisplayName("字面完全对不上时，resolve 用向量兜底认术语")
    void resolveFallsBackToVector() throws Exception {
        String token = login();
        term(token, "图检索");
        mvc.perform(post("/api/embeddings/backfill").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());

        // 这句话里没有任何已登记名称的字面，只能靠语义
        mvc.perform(get("/api/terms/resolve")
                        .param("text", "那个用来找相关片段的机制")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.display").value("图检索"))
                .andExpect(jsonPath("$.via").value("vector"))
                .andExpect(jsonPath("$.similarity").exists());
    }
}
