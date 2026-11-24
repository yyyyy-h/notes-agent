package com.notesagent.ask;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notesagent.auth.PasswordHasher;
import com.notesagent.auth.UserRepository;
import com.notesagent.support.PostgresTestContainer;
import java.util.List;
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

/** 答疑：随时可问，不推进状态。 */
@SpringBootTest(properties = "agent.enabled=true")
@AutoConfigureMockMvc
@Import(AskTest.StubConfig.class)
class AskTest {

    static class StubAnswer implements AnswerPort {
        Answer next = new Answer("**实体**是文本里能指代某样东西的片段。", List.of());
        int calls = 0;

        String lastMode = null;

        @Override
        public Answer ask(UUID ownerId, String termName, String question, int remainingBudget,
                          String mode) {
            calls++;
            lastMode = mode;
            return next;
        }
    }

    @TestConfiguration
    static class StubConfig {
        @Bean
        @Primary
        StubAnswer stubAnswer() {
            return new StubAnswer();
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
    private StubAnswer stub;

    private String login() throws Exception {
        String username = "ak_" + UUID.randomUUID().toString().substring(0, 8);
        users.insert(UUID.randomUUID(), username, hasher.hash(PASSWORD));
        MvcResult r = mvc.perform(post("/api/auth/login").contentType(APPLICATION_JSON)
                        .content("{\"username\":\"%s\",\"password\":\"%s\"}".formatted(username, PASSWORD)))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString()).get("token").asText();
    }

    private String explainedTerm(String token, String name) throws Exception {
        MvcResult r = mvc.perform(post("/api/terms").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON).content("{\"name\":\"%s\"}".formatted(name)))
                .andExpect(status().isOk()).andReturn();
        String id = objectMapper.readTree(r.getResponse().getContentAsString()).get("id").asText();
        mvc.perform(post("/api/queue").header("Authorization", "Bearer " + token)
                .contentType(APPLICATION_JSON).content("{\"termId\":\"%s\"}".formatted(id)));
        mvc.perform(post("/api/terms/" + id + "/explain").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"text\":\"讲解文本\",\"newTerms\":[]}"))
                .andExpect(status().isOk());
        return id;
    }

    @Test
    @DisplayName("答疑返回回答，且不改变术语状态")
    void answersWithoutAdvancingState() throws Exception {
        String token = login();
        String id = explainedTerm(token, "答疑_实体");
        int before = stub.calls;

        mvc.perform(post("/api/terms/" + id + "/ask")
                        .header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"question\":\"具体什么是实体？\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").isNotEmpty());

        // 状态仍是 explained（答疑不推进）
        MvcResult r = mvc.perform(get("/api/terms/" + id).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn();
        assertThat(objectMapper.readTree(r.getResponse().getContentAsString())
                .get("status").asText()).isEqualTo("explained");
        assertThat(stub.calls).isGreaterThan(before);
    }

    @Test
    @DisplayName("展开模式（style=deep）会透传到答疑端口")
    void deepModeIsPassedThrough() throws Exception {
        String token = login();
        String id = explainedTerm(token, "答疑_deep");
        stub.next = new AnswerPort.Answer("**结论** 展开讲。", List.of());

        mvc.perform(post("/api/terms/" + id + "/ask")
                        .header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"question\":\"展开讲讲\",\"style\":\"deep\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("deep"));
        assertThat(stub.lastMode).isEqualTo("deep");
    }

    @Test
    @DisplayName("答疑里声明新术语会被入库并入队")
    void declaredTermsAreIntroduced() throws Exception {
        String token = login();
        String id = explainedTerm(token, "答疑_声明");
        stub.next = new AnswerPort.Answer("**三元组**是（头实体, 关系, 尾实体）。", List.of("三元组"));

        mvc.perform(post("/api/terms/" + id + "/ask")
                        .header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"question\":\"三元组是什么？\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.newTerms[0]").value("三元组"));
    }

    @Test
    @DisplayName("答疑里用了未声明的术语 → 只给警告，仍然回答")
    void rejectsUndeclaredTerm() throws Exception {
        String token = login();
        // 造一个"已登记未解释"的词
        MvcResult leak = mvc.perform(post("/api/terms").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON).content("{\"name\":\"泄露概念\"}"))
                .andExpect(status().isOk()).andReturn();
        String leakId = objectMapper.readTree(leak.getResponse().getContentAsString()).get("id").asText();
        mvc.perform(post("/api/queue").header("Authorization", "Bearer " + token)
                .contentType(APPLICATION_JSON).content("{\"termId\":\"%s\"}".formatted(leakId)));

        String id = explainedTerm(token, "答疑_泄露");
        stub.next = new AnswerPort.Answer("这里提到了泄露概念但没有声明。", List.of());

        mvc.perform(post("/api/terms/" + id + "/ask")
                        .header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"question\":\"随便问问\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").isNotEmpty())
                .andExpect(jsonPath("$.warnings[0]").exists());
    }

    @Test
    @DisplayName("问的是某个未掌握的术语时，回答里出现它不算违规（误伤修复）")
    void askingAboutTheTermItselfIsAllowed() throws Exception {
        String token = login();
        // 造一个"已入队但未解释"的三次握手
        MvcResult r = mvc.perform(post("/api/terms").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON).content("{\"name\":\"三次握手\"}"))
                .andExpect(status().isOk()).andReturn();
        String shaking = objectMapper.readTree(r.getResponse().getContentAsString()).get("id").asText();
        mvc.perform(post("/api/queue").header("Authorization", "Bearer " + token)
                .contentType(APPLICATION_JSON).content("{\"termId\":\"%s\"}".formatted(shaking)));

        String id = explainedTerm(token, "答疑_自问自答");
        // 回答里出现了被问的那个词
        stub.next = new AnswerPort.Answer("三次握手是建立连接时交换初始序号的三步过程。", List.of());

        mvc.perform(post("/api/terms/" + id + "/ask")
                        .header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"question\":\"什么是三次握手\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value(
                        org.hamcrest.Matchers.containsString("三次握手")));
    }
}
