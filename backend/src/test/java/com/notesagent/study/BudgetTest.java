package com.notesagent.study;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 术语预算与未定义词校验（切片 4 / 规则 2 与规则 3）。
 *
 * <p>核心断言：
 * <ol>
 *   <li>一段最多 2 个新术语，第 3 个被拒；</li>
 *   <li>被拒时**不产生副作用**（不建术语、不入队）；</li>
 *   <li>同一段的重复提交**累计**计数（重试不重置预算）；</li>
 *   <li>讲解里用了未解释的术语 → 拒绝；</li>
 *   <li>声明的新术语自动创建并入队。</li>
 * </ol>
 */
@SpringBootTest
@AutoConfigureMockMvc
class BudgetTest {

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
        String username = "bd_" + UUID.randomUUID().toString().substring(0, 8);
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

    private void enqueue(String token, String termId) throws Exception {
        mvc.perform(post("/api/queue").header("Authorization", "Bearer " + token)
                .contentType(APPLICATION_JSON).content("{\"termId\":\"%s\"}".formatted(termId)));
    }

    private MvcResult explain(String token, String termId, String text, String... newTerms)
            throws Exception {
        StringBuilder arr = new StringBuilder("[");
        for (int i = 0; i < newTerms.length; i++) {
            if (i > 0) {
                arr.append(',');
            }
            arr.append("{\"name\":\"").append(newTerms[i]).append("\"}");
        }
        arr.append(']');
        String body = "{\"text\":\"%s\",\"newTerms\":%s}".formatted(text, arr);
        return mvc.perform(post("/api/terms/" + termId + "/explain")
                        .header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content(body))
                .andReturn();
    }

    private JsonNode termsList(String token) throws Exception {
        MvcResult r = mvc.perform(get("/api/terms").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString());
    }

    private JsonNode queue(String token) throws Exception {
        MvcResult r = mvc.perform(get("/api/queue").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString());
    }

    @Test
    @DisplayName("引入 2 个新术语通过，且两个都自动入队")
    void twoNewTermsAllowedAndQueued() throws Exception {
        String token = login();
        String objective = term(token, "目标_two");
        enqueue(token, objective);

        MvcResult r = explain(token, objective, "这段讲解带出两个新词", "新词甲", "新词乙");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        JsonNode body = objectMapper.readTree(r.getResponse().getContentAsString());
        assertThat(body.get("newTermCount").asInt()).isEqualTo(2);

        // 目标术语解释完成后出队；两个新词应在队列里
        JsonNode q = queue(token);
        assertThat(q.get("total").asInt()).isEqualTo(2);
        assertThat(q.get("items").toString()).contains("新词甲").contains("新词乙");
    }

    @Test
    @DisplayName("第 3 个新术语被拒，且拒绝时不创建该术语")
    void thirdNewTermRejectedWithoutSideEffects() throws Exception {
        String token = login();
        String objective = term(token, "目标_three");
        enqueue(token, objective);

        assertThat(explain(token, objective, "先来两个", "词一", "词二").getResponse().getStatus())
                .isEqualTo(200);

        MvcResult rejected = explain(token, objective, "再来第三个", "词三");
        assertThat(rejected.getResponse().getStatus()).isEqualTo(409);
        assertThat(objectMapper.readTree(rejected.getResponse().getContentAsString())
                .get("code").asText()).isEqualTo("TERM_BUDGET_EXCEEDED");

        // 词三 不应被创建
        assertThat(termsList(token).toString()).doesNotContain("词三");
    }

    @Test
    @DisplayName("讲解里用了未解释的术语 → 409 TERM_UNDEFINED_USED")
    void usingUnexplainedTermIsRejected() throws Exception {
        String token = login();
        String leaked = term(token, "泄露词");
        enqueue(token, leaked);

        String objective = term(token, "目标_undef");
        enqueue(token, objective);

        MvcResult r = explain(token, objective, "这里直接用了泄露词但没解释");
        assertThat(r.getResponse().getStatus()).isEqualTo(409);
        assertThat(objectMapper.readTree(r.getResponse().getContentAsString())
                .get("code").asText()).isEqualTo("TERM_UNDEFINED_USED");
    }

    @Test
    @DisplayName("同一段内重复声明同一个新术语 → 409 DUPLICATE_DECLARATION")
    void duplicateDeclarationIsRejected() throws Exception {
        String token = login();
        String objective = term(token, "目标_dup");
        enqueue(token, objective);

        MvcResult r = explain(token, objective, "重复声明", "同一个词", "同一个词");
        assertThat(r.getResponse().getStatus()).isEqualTo(409);
        assertThat(objectMapper.readTree(r.getResponse().getContentAsString())
                .get("code").asText()).isEqualTo("DUPLICATE_DECLARATION");
    }

    @Test
    @DisplayName("同一目标的第二次提交会累计计数：先 2 个，再 1 个就超限")
    void retryAccumulatesBudget() throws Exception {
        String token = login();
        String objective = term(token, "目标_accum");
        enqueue(token, objective);

        assertThat(explain(token, objective, "第一次讲解", "甲", "乙").getResponse().getStatus())
                .isEqualTo(200);
        // 重试不重置：再声明 1 个就变成 3
        MvcResult second = explain(token, objective, "第二次讲解", "丙");
        assertThat(second.getResponse().getStatus()).isEqualTo(409);
        assertThat(objectMapper.readTree(second.getResponse().getContentAsString())
                .get("code").asText()).isEqualTo("TERM_BUDGET_EXCEEDED");
    }

    @Test
    @DisplayName("最长匹配：声明「重试机制」后，不再因为包含「重试」而误报")
    void longestMatchAvoidsFalsePositive() throws Exception {
        String token = login();
        // 库里已有两个未解释的词：重试、重试机制
        String retry = term(token, "重试");
        enqueue(token, retry);
        String retryMech = term(token, "重试机制");
        enqueue(token, retryMech);

        String objective = term(token, "目标_longest");
        enqueue(token, objective);

        // 讲解里出现"重试机制"，并把它声明为新术语（复用已有的）
        MvcResult r = explain(token, objective, "所谓重试机制，就是失败后再来一次", "重试机制");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("没声明时仍然拦截（规则 3 不被削弱）")
    void longestMatchStillBlocksUndeclared() throws Exception {
        String token = login();
        String retry = term(token, "重试");
        enqueue(token, retry);

        String objective = term(token, "目标_longest2");
        enqueue(token, objective);

        MvcResult r = explain(token, objective, "这里直接用到了重试但没有声明");
        assertThat(r.getResponse().getStatus()).isEqualTo(409);
        assertThat(objectMapper.readTree(r.getResponse().getContentAsString())
                .get("code").asText()).isEqualTo("TERM_UNDEFINED_USED");
    }
}
