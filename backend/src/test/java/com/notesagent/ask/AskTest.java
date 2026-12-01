package com.notesagent.ask;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notesagent.auth.PasswordHasher;
import com.notesagent.auth.UserRepository;
import com.notesagent.chat.ConversationRepository;
import com.notesagent.support.PythonWorkflowTestContainer;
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
        Context lastContext;

        @Override
        public Answer ask(UUID ownerId, String termName, String question, int remainingBudget,
                          String mode, Context context) {
            lastContext = context;
            return ask(ownerId, termName, question, remainingBudget, mode);
        }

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
    private StubAnswer stub;
    @Autowired
    private ConversationRepository conversations;
    @Autowired
    private com.notesagent.study.StudyDataAccess studyData;

    @Test
    void studyDataUsesSingleUseGrantsBoundToTheOwnerAndRoute() throws Exception {
        UUID owner = UUID.randomUUID();
        String token = login(owner);
        String term = explainedTerm(token, "线程");
        explainedTerm(token, "进程");
        explainedTerm(login(), "另一账户私有术语");
        try (var grant = studyData.allowPrerequisite(owner, UUID.fromString(term))) {
            mvc.perform(post("/internal/study-data/planning-dependencies")
                    .header("X-Study-Data-Capability", grant.token()).contentType(APPLICATION_JSON)
                    .content("{\"text\":\"进程\"}")).andExpect(status().isUnauthorized());
            mvc.perform(post("/internal/study-data/prerequisite")
                    .header("X-Study-Data-Capability", grant.token()).contentType(APPLICATION_JSON)
                    .content("{\"text\":\"进程\"}")).andExpect(status().isOk())
                    .andExpect(jsonPath("$.evidence.name").value("进程"));
            mvc.perform(post("/internal/study-data/prerequisite")
                    .header("X-Study-Data-Capability", grant.token()).contentType(APPLICATION_JSON)
                    .content("{\"text\":\"进程\"}")).andExpect(status().isUnauthorized());
        }
        try (var grant = studyData.allowPrerequisite(owner, UUID.fromString(term))) {
            mvc.perform(post("/internal/study-data/prerequisite")
                    .header("X-Study-Data-Capability", grant.token()).contentType(APPLICATION_JSON)
                    .content("{\"text\":\"另一账户私有术语\"}")).andExpect(status().isOk())
                    .andExpect(jsonPath("$.evidence.name").value(""));
        }
    }

    private String login() throws Exception {
        return login(UUID.randomUUID());
    }

    private String login(UUID owner) throws Exception {
        String username = "ak_" + UUID.randomUUID().toString().substring(0, 8);
        users.insert(owner, username, hasher.hash(PASSWORD));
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
    void explainsFollowUpsWithOwnedConversationContext() throws Exception {
        UUID owner = UUID.randomUUID();
        String token = login(owner);
        String term = explainedTerm(token, "上下文测试");
        MvcResult created = mvc.perform(post("/api/conversations").header("Authorization", "Bearer " + token)
                .contentType(APPLICATION_JSON).content("{}")).andExpect(status().isOk()).andReturn();
        String conversation = objectMapper.readTree(created.getResponse().getContentAsString()).path("id").asText();
        UUID handoff = UUID.randomUUID();
        String intent = "{\"originalQuestion\":\"为什么会漏加\",\"requestEvidence\":\"想系统学习\",\"version\":2}";
        assertThat(conversations.saveStudyHandoff(owner, UUID.fromString(conversation), null, handoff,
                "计数器", intent)).isTrue();
        var session = mvc.perform(post("/api/sessions").header("Authorization", "Bearer " + token)
                .contentType(APPLICATION_JSON).content("""
                        {"targetTermId":"%s"}
                        """.formatted(term))).andExpect(status().isOk()).andReturn();
        String sessionId = objectMapper.readTree(session.getResponse().getContentAsString()).path("sessionId").asText();
        var plan = mvc.perform(post("/api/conversations/" + conversation + "/messages")
                .header("Authorization", "Bearer " + token).contentType(APPLICATION_JSON).content("""
                        {"role":"plan","content":"测试路径","meta":{"state":"pending","plan":{"goal":"计数器","studyHandoffId":"%s",
                         "nodes":[{"name":"上下文测试","why":"先理解比较","focus":"失败后重读","nextUse":"重试循环"}]}}}
                        """.formatted(handoff))).andExpect(status().isOk()).andReturn();
        String messageId = objectMapper.readTree(plan.getResponse().getContentAsString()).path("id").asText();
        mvc.perform(patch("/api/conversations/" + conversation + "/messages/" + messageId + "/plan-state")
                .header("Authorization", "Bearer " + token).contentType(APPLICATION_JSON)
                .content("""
                        {"sessionId":"%s"}
                        """.formatted(sessionId))).andExpect(status().isNoContent());
        mvc.perform(post("/api/conversations/" + conversation + "/messages").header("Authorization", "Bearer " + token)
                .contentType(APPLICATION_JSON).content("""
                        {"role":"agent","content":"先比较预期值","meta":{"lessonTermId":"%s"}}
                        """.formatted(term)))
                .andExpect(status().isOk());
        String request = """
                {"question":"为什么这样做？","conversationId":"%s"}
                """.formatted(conversation);
        mvc.perform(post("/api/terms/" + term + "/ask").header("Authorization", "Bearer " + token)
                .contentType(APPLICATION_JSON).content(request)).andExpect(status().isOk());
        assertThat(stub.lastContext.explanation()).isEqualTo("先比较预期值");
        assertThat(stub.lastContext.teachingTask()).isEqualTo(
                new com.notesagent.study.TeachingTask("计数器", "先理解比较", "失败后重读", "重试循环",
                        objectMapper.readTree(intent)));
        assertThat(stub.lastContext.history()).containsExactly(new AnswerPort.Turn("agent", "先比较预期值"));
        UUID source = UUID.randomUUID();
        UUID conversationKey = UUID.fromString(conversation);
        String correction = "我懂共享变量，卡的是何时看到修改";
        conversations.appendMessage(owner, conversationKey, source, "you", "问：" + correction, null);
        String correctionRequest = """
                {"question":"%s","conversationId":"%s","sourceMessageId":"%s"}
                """.formatted(correction, conversation, source);
        var previousResponse = stub.next;
        stub.next = new AnswerPort.Answer("沿着可见性继续解释。", List.of(), null,
                new com.notesagent.study.FormalNodeMemory.Correction(correction, "共享变量", "可见性"));
        try {
            mvc.perform(post("/api/terms/" + term + "/ask").header("Authorization", "Bearer " + token)
                    .contentType(APPLICATION_JSON).content(correctionRequest))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.nodeCorrectionVersion").value(1));
            mvc.perform(post("/api/terms/" + term + "/ask").header("Authorization", "Bearer " + token)
                    .contentType(APPLICATION_JSON).content(correctionRequest))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.nodeCorrectionVersion").doesNotExist());
        } finally {
            stub.next = previousResponse;
        }
        mvc.perform(post("/api/terms/" + term + "/ask").header("Authorization", "Bearer " + token)
                .contentType(APPLICATION_JSON).content(request)).andExpect(status().isOk());
        assertThat(stub.lastContext.nodeUnderstanding().correction().blocker()).isEqualTo("可见性");
        String anotherNode = explainedTerm(token, "同一会话里的另一个术语");
        mvc.perform(post("/api/terms/" + anotherNode + "/ask").header("Authorization", "Bearer " + token)
                .contentType(APPLICATION_JSON).content(request)).andExpect(status().isOk());
        assertThat(stub.lastContext.nodeUnderstanding()).isNull();

        explainedTerm(token, "前置比较");
        String originalQuestion = "第 二 步为什么需要前置比较？";
        String askPath = "/api/terms/" + term + "/ask";
        try {
            stub.next = withTool("先补上这个前置。", "前置比较", "ok");
            mvc.perform(post(askPath).header("Authorization", "Bearer " + token).contentType(APPLICATION_JSON)
                    .content("{\"question\":\"%s\",\"conversationId\":\"%s\"}".formatted(originalQuestion, conversation)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.savedReturnPoint").value(true));

            stub.next = new AnswerPort.Answer("举个例子。", List.of(), null, null, "虚构的返回指令");
            mvc.perform(post(askPath).header("Authorization", "Bearer " + token).contentType(APPLICATION_JSON)
                    .content("{\"question\":\"能举个例子吗？\",\"conversationId\":\"%s\"}".formatted(conversation)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.resumedOriginalLesson").doesNotExist());
            assertThat(stub.lastContext.returnPoint().question()).isEqualTo(originalQuestion);
            assertThat(stub.lastContext.returnPoint().stepNumber()).isEqualTo(2);
            mvc.perform(post("/api/terms/" + anotherNode + "/ask").header("Authorization", "Bearer " + token)
                    .contentType(APPLICATION_JSON).content(request)).andExpect(status().isOk());
            assertThat(stub.lastContext.returnPoint()).isNull();

            stub.next = new AnswerPort.Answer("回到第二步。", List.of(), null, null, "继续原问题");
            mvc.perform(post(askPath).header("Authorization", "Bearer " + token).contentType(APPLICATION_JSON)
                    .content("{\"question\":\"继续原问题\",\"conversationId\":\"%s\"}".formatted(conversation)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.resumedOriginalLesson").value(true));
            mvc.perform(post(askPath).header("Authorization", "Bearer " + token).contentType(APPLICATION_JSON)
                    .content(request)).andExpect(status().isOk());
            assertThat(stub.lastContext.returnPoint()).isNull();
        } finally {
            stub.next = previousResponse;
        }

        String otherToken = login();
        String otherTerm = explainedTerm(otherToken, "另一个账号的术语");
        int before = stub.calls;
        mvc.perform(post("/api/terms/" + otherTerm + "/ask").header("Authorization", "Bearer " + otherToken)
                .contentType(APPLICATION_JSON).content(request)).andExpect(status().isNotFound());
        assertThat(stub.calls).isEqualTo(before);
    }

    @Test
    void resolvesOnePrerequisiteAndReturnsToTheOriginalQuestion() throws Exception {
        String token = login();
        String term = explainedTerm(token, "CAS");
        explainedTerm(token, "原子性");
        var original = stub.next;
        stub.next = withTool("补清原子性后回到机制图第二步。", "原子性", "ok");
        int before = stub.calls;
        try {
            mvc.perform(post("/api/terms/" + term + "/ask").header("Authorization", "Bearer " + token)
                            .contentType(APPLICATION_JSON).content("""
                                    {"question":"机制图第二步里，原子性是怎么保证的？"}
                                    """))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.expandedPrerequisite").value("原子性"))
                    .andExpect(jsonPath("$.toolTrace.version").value(1))
                    .andExpect(jsonPath("$.toolTrace.status").value("ok"))
                    .andExpect(jsonPath("$.answer").value("补清原子性后回到机制图第二步。"))
                    .andExpect(jsonPath("$.newTerms").isEmpty());
            assertThat(stub.calls - before).isEqualTo(1);
        } finally {
            stub.next = original;
        }
    }

    @Test
    void failedPrerequisiteFollowupUsesTheDirectAnswer() throws Exception {
        String token = login();
        String term = explainedTerm(token, "重试");
        var original = stub.next;
        stub.next = withTool("先直接说明如何重试。", null, "timeout");
        try {
            mvc.perform(post("/api/terms/" + term + "/ask").header("Authorization", "Bearer " + token)
                            .contentType(APPLICATION_JSON).content("{\"question\":\"为什么可以重试？\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.answer").value("先直接说明如何重试。"))
                    .andExpect(jsonPath("$.toolTrace.status").value("timeout"))
                    .andExpect(jsonPath("$.expandedPrerequisite").doesNotExist());
        } finally {
            stub.next = original;
        }
    }

    private AnswerPort.Answer withTool(String answer, String expanded, String status) {
        var trace = objectMapper.createObjectNode().put("status", status).put("version", 1);
        return new AnswerPort.Answer(answer, List.of(), null, null, null, null,
                new AnswerPort.ToolRun(trace, expanded, expanded != null, List.of()));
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
