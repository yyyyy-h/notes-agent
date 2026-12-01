package com.notesagent.goal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notesagent.api.ApiException;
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

/**
 * 目标分解：Agent 提议 → 内核校验 → 用户点头 → 落库。
 *
 * <p>重点验证内核**不信任**提案：环、越界边类型、顺序错、缺目标，全部拒绝。
 */
@SpringBootTest(properties = "agent.enabled=true")
@AutoConfigureMockMvc
@Import(GoalPlanTest.StubPlanConfig.class)
class GoalPlanTest {

    /** 可编排的假规划器。 */
    static class StubPlan implements PlanPort {
        Plan next;
        int calls = 0;
        JsonNode learningIntent;

        @Override
        public Plan propose(UUID ownerId, String goal, List<TermRef> existingTerms,
                            List<EdgeRef> existingEdges) {
            calls++;
            return next;
        }

        @Override
        public Plan propose(UUID ownerId, String goal, List<TermRef> terms, List<EdgeRef> edges,
                            List<com.notesagent.retrieval.Material> materials, JsonNode intent) {
            learningIntent = intent;
            return propose(ownerId, goal, terms, edges);
        }
    }

    @TestConfiguration
    static class StubPlanConfig {
        @Bean
        @Primary
        StubPlan stubPlan() {
            return new StubPlan();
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
    private StubPlan stub;
    @Autowired
    private ConversationRepository conversations;

    private String login() throws Exception {
        return login(UUID.randomUUID());
    }

    private String login(UUID owner) throws Exception {
        String username = "gl_" + UUID.randomUUID().toString().substring(0, 8);
        users.insert(owner, username, hasher.hash(PASSWORD));
        MvcResult r = mvc.perform(post("/api/auth/login").contentType(APPLICATION_JSON)
                        .content("{\"username\":\"%s\",\"password\":\"%s\"}".formatted(username, PASSWORD)))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString()).get("token").asText();
    }

    @Test
    void usesOnlyTheHandoffForThisOwnerConversationAndGoal() throws Exception {
        UUID owner = UUID.randomUUID();
        UUID conversation = UUID.randomUUID();
        UUID handoff = UUID.randomUUID();
        String token = login(owner);
        conversations.insert(owner, conversation, "线程");
        assertThat(conversations.saveStudyHandoff(owner, conversation, null, handoff, "线程",
                "{\"version\":2,\"confusion\":\"共享资源的可见性\"}")).isTrue();
        stub.next = goodPlan("线程");

        String request = """
                {"goal":"线程","conversationId":"%s","studyHandoffId":"%s"}
                """.formatted(conversation, handoff);
        mvc.perform(post("/api/goals/propose").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON).content(request))
                .andExpect(status().isOk()).andExpect(jsonPath("$.plan.studyHandoffId").value(handoff.toString()));
        assertThat(stub.learningIntent.path("version").asInt()).isEqualTo(2);
        assertThat(stub.learningIntent.path("confusion").asText()).isEqualTo("共享资源的可见性");
        for (String wrong : List.of(request.replace("线程", "锁"), request.replace(conversation.toString(), UUID.randomUUID().toString()))) {
            mvc.perform(post("/api/goals/propose").header("Authorization", "Bearer " + token)
                            .contentType(APPLICATION_JSON).content(wrong))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("STUDY_HANDOFF_INVALID"));
        }
        mvc.perform(post("/api/goals/propose").header("Authorization", "Bearer " + login())
                        .contentType(APPLICATION_JSON).content(request))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("STUDY_HANDOFF_INVALID"));
    }

    private static PlanPort.Plan goodPlan(String goal) {
        return new PlanPort.Plan(
                goal,
                List.of(new PlanPort.Node("进程", "unknown", "线程依附进程"),
                        new PlanPort.Node(goal, "unknown", "目标")),
                List.of(new PlanPort.Edge("进程", goal, "prerequisite", "先懂进程")),
                List.of("进程", goal),
                "线程是进程内部的执行单元");
    }

    private static String planJson(String goal) {
        return """
                {"goal":"%s","plan":{"goal":"%s","nodes":[
                  {"name":"进程","status":"unknown","why":"线程依附进程"},
                  {"name":"%s","status":"unknown","why":"目标"}],
                 "edges":[{"from":"进程","to":"%s","type":"prerequisite","why":"先懂进程"}],
                 "order":["进程","%s"],"rationale":"线程是进程内部执行单元"}}
                """.formatted(goal, goal, goal, goal, goal);
    }

    @Test
    @DisplayName("propose 只返回提案，不落库")
    void proposeDoesNotPersist() throws Exception {
        String token = login();
        stub.next = goodPlan("线程");

        mvc.perform(post("/api/goals/propose").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON).content("{\"goal\":\"线程\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.plan.order[0]").value("进程"));

        MvcResult terms = mvc.perform(get("/api/terms").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn();
        assertThat(objectMapper.readTree(terms.getResponse().getContentAsString())
                .get("total").asInt()).isZero();
    }

    @Test
    @DisplayName("apply 建节点、建计划边、自动入队")
    void applyCreatesGraphAndQueue() throws Exception {
        String token = login();
        stub.next = goodPlan("线程");

        MvcResult r = mvc.perform(post("/api/goals/apply").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON).content(planJson("线程")))
                .andExpect(status().isOk()).andReturn();
        JsonNode body = objectMapper.readTree(r.getResponse().getContentAsString());
        assertThat(body.get("createdNodes").asInt()).isEqualTo(2);
        assertThat(body.get("createdEdges").asInt()).isEqualTo(1);

        // 两个节点都应入队（自动，不需要用户点）
        MvcResult q = mvc.perform(get("/api/queue").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn();
        assertThat(objectMapper.readTree(q.getResponse().getContentAsString())
                .get("total").asInt()).isEqualTo(2);
    }

    @Test
    @DisplayName("环 → 422 PLAN_CYCLE")
    void rejectsCycle() throws Exception {
        String token = login();
        stub.next = goodPlan("线程");
        String body = """
                {"goal":"线程","plan":{"goal":"线程","nodes":[
                  {"name":"进程","status":"unknown"},{"name":"线程","status":"unknown"}],
                 "edges":[{"from":"进程","to":"线程","type":"prerequisite"},
                          {"from":"线程","to":"进程","type":"prerequisite"}],
                 "order":["进程","线程"]}}
                """;
        mvc.perform(post("/api/goals/apply").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON).content(body))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("PLAN_CYCLE"));
    }

    @Test
    @DisplayName("计划层不允许的边类型 → 422 PLAN_BAD_EDGE_TYPE")
    void rejectsKnowledgeOnlyEdgeType() throws Exception {
        String token = login();
        stub.next = goodPlan("线程");
        String body = """
                {"goal":"线程","plan":{"goal":"线程","nodes":[
                  {"name":"进程","status":"unknown"},{"name":"线程","status":"unknown"}],
                 "edges":[{"from":"进程","to":"线程","type":"used_for"}],
                 "order":["进程","线程"]}}
                """;
        mvc.perform(post("/api/goals/apply").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON).content(body))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("PLAN_BAD_EDGE_TYPE"));
    }

    @Test
    @DisplayName("顺序不满足拓扑 → 422 PLAN_BAD_ORDER")
    void rejectsBadOrder() throws Exception {
        String token = login();
        stub.next = goodPlan("线程");
        String body = """
                {"goal":"线程","plan":{"goal":"线程","nodes":[
                  {"name":"进程","status":"unknown"},{"name":"线程","status":"unknown"}],
                 "edges":[{"from":"进程","to":"线程","type":"prerequisite"}],
                 "order":["线程","进程"]}}
                """;
        mvc.perform(post("/api/goals/apply").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON).content(body))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("PLAN_BAD_ORDER"));
    }

    @Test
    @DisplayName("路径里没有目标节点 → 422 PLAN_MISSING_GOAL")
    void rejectsMissingGoal() throws Exception {
        String token = login();
        stub.next = goodPlan("线程");
        String body = """
                {"goal":"随便说点什么","plan":{"goal":"不存在的术语","nodes":[
                  {"name":"进程","status":"unknown"},{"name":"线程","status":"unknown"}],
                 "edges":[{"from":"进程","to":"线程","type":"prerequisite"}],
                 "order":["进程","线程"]}}
                """;
        mvc.perform(post("/api/goals/apply").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON).content(body))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("PLAN_MISSING_GOAL"));
    }

    @Test
    @DisplayName("未启用 agent 时 propose 明确报 503，不编路径")
    void disabledAgentFailsClosed() {
        PlanPort port = new DisabledPlanPort();
        assertThatThrownBy(() -> port.propose(UUID.randomUUID(), "线程", List.of(), List.of()))
                .isInstanceOf(ApiException.class)
                .hasFieldOrPropertyWithValue("code", "AGENT_DISABLED");
    }

    @Test
    @DisplayName("已掌握的前置会被内核过滤掉（不再重复教）")
    void masteredPrerequisiteIsDropped() throws Exception {
        String token = login();
        // 「重试」自认掌握
        MvcResult mk = mvc.perform(post("/api/terms").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON).content("{\"name\":\"重试\"}"))
                .andExpect(status().isOk()).andReturn();
        String retry = objectMapper.readTree(mk.getResponse().getContentAsString()).get("id").asText();
        mvc.perform(post("/api/queue").header("Authorization", "Bearer " + token)
                .contentType(APPLICATION_JSON).content("{\"termId\":\"%s\"}".formatted(retry)));
        mvc.perform(post("/api/terms/" + retry + "/explain").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"text\":\"讲解\",\"newTerms\":[]}"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/terms/" + retry + "/self-confirm")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());

        // 模型仍把「重试」列为前置
        stub.next = new PlanPort.Plan("幂等",
                List.of(new PlanPort.Node("重试", "confirmed", "已经会了"),
                        new PlanPort.Node("幂等", "unknown", "目标")),
                List.of(new PlanPort.Edge("重试", "幂等", "prerequisite", "先懂重试")),
                List.of("重试", "幂等"), "重试是前提");

        mvc.perform(post("/api/goals/propose").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON).content("{\"goal\":\"幂等\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.plan.order.length()").value(1))
                .andExpect(jsonPath("$.plan.order[0]").value("幂等"))
                .andExpect(jsonPath("$.plan.edges.length()").value(0));
    }
}
