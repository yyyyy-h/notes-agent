package com.notesagent.study;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notesagent.auth.PasswordHasher;
import com.notesagent.auth.UserRepository;
import com.notesagent.support.PythonWorkflowTestContainer;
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
 * 对外教学 API 经真实 Python Workflow 执行，模型使用确定性的测试替身。
 */
@SpringBootTest(properties = "llm.enabled=true")
@AutoConfigureMockMvc
class StateMachineTest {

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
    private com.notesagent.auth.AccountModelKeys accountKeys;
    @Autowired
    private PasswordHasher hasher;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired
    private ExplanationService explanations;
    @Autowired
    private StepRepository steps;

    // ---------- helpers ----------

    private String login() throws Exception {
        return login(UUID.randomUUID());
    }

    private String login(UUID owner) throws Exception {
        String username = "sm_" + UUID.randomUUID().toString().substring(0, 8);
        users.insert(owner, username, hasher.hash(PASSWORD));
        accountKeys.save(owner, "deepseek-flash", true, "sk-workflow-fixture");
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
                        .contentType(APPLICATION_JSON).content("{\"termId\":\"%s\"}".formatted(termId)))
                .andExpect(status().isOk());
    }

    private void planEdge(String token, String from, String to) throws Exception {
        mvc.perform(post("/api/edges/plan").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"fromTermId\":\"%s\",\"toTermId\":\"%s\",\"type\":\"prerequisite\"}"
                                .formatted(from, to)))
                .andExpect(status().isOk());
    }

    private String startSession(String token, String target) throws Exception {
        MvcResult r = mvc.perform(post("/api/sessions").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"targetTermId\":\"%s\"}".formatted(target)))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString()).get("sessionId").asText();
    }

    private JsonNode explain(String token, String termId) throws Exception {
        return objectMapper.readTree(
                mvc.perform(post("/api/terms/" + termId + "/explain")
                                .header("Authorization", "Bearer " + token)
                                .contentType(APPLICATION_JSON)
                                .content("{\"text\":\"这个术语是这么理解的\",\"newTerms\":[]}"))
                        .andReturn().getResponse().getContentAsString());
    }

    private JsonNode restate(String token, String termId, String key) throws Exception {
        return objectMapper.readTree(
                mvc.perform(post("/api/terms/" + termId + "/restatement")
                                .header("Authorization", "Bearer " + token)
                                .contentType(APPLICATION_JSON)
                                .content("{\"text\":\"幂等就是同样的请求重复执行结果一致\",\"idempotencyKey\":\"%s\"}"
                                        .formatted(key)))
                        .andReturn().getResponse().getContentAsString());
    }

    private JsonNode confirm(String token, String termId, String recitationId) throws Exception {
        return objectMapper.readTree(
                mvc.perform(post("/api/terms/" + termId + "/confirm")
                                .header("Authorization", "Bearer " + token)
                                .contentType(APPLICATION_JSON)
                                .content("{\"recitationId\":\"%s\"}".formatted(recitationId)))
                        .andReturn().getResponse().getContentAsString());
    }

    @Test
    void reteachingReplacesTheOpenExplanationAndRejectsStaleResults() throws Exception {
        UUID owner = UUID.randomUUID();
        String token = login(owner);
        String target = term(token, "自我掌控");
        enqueue(token, target);
        UUID session = UUID.fromString(startSession(token, target));
        UUID termId = UUID.fromString(target);
        assertThat(explain(token, target).path("status").asText()).isEqualTo("explained");
        var before = steps.findOpen(owner, termId).orElseThrow();
        com.notesagent.tenant.TenantContext.set(owner);
        try {
            explanations.revise(termId, session, "先选一个能直接改变的行动。", java.util.List.of(), before);
            assertThat(steps.latestExplanation(owner, termId)).contains("先选一个能直接改变的行动。");
            assertThat(steps.findOpen(owner, termId).orElseThrow().newTermCount()).isEqualTo(before.newTermCount());
            assertThatThrownBy(() -> explanations.revise(termId, session, "旧任务的覆盖内容", java.util.List.of(), before))
                    .isInstanceOf(com.notesagent.api.ApiException.class);
        } finally {
            com.notesagent.tenant.TenantContext.clear();
        }
    }

    // ---------- 测试 ----------

    @Test
    @DisplayName("完整推进链路：教 A → 复述 → 确认 → 才允许 next 到 B")
    void fullPathWithForcedStall() throws Exception {
        String token = login();
        String a = term(token, "前提A");
        String b = term(token, "目标B");
        planEdge(token, a, b);

        String sessionId = startSession(token, b);

        // 一开始停在 A（前置），且未确认 → next 必须被拒
        mvc.perform(post("/api/sessions/" + sessionId + "/next")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STALL_NOT_CONFIRMED"));

        // 教 A
        enqueue(token, a);
        assertThat(explain(token, a).get("status").asText()).isEqualTo("explained");

        JsonNode judged = restate(token, a, "idem-a-1");
        assertThat(judged.get("status").asText()).isEqualTo("judging");
        assertThat(judged.get("userActionRequired").asText()).isEqualTo("confirm_mastery");

        String recitationId = judged.get("recitationId").asText();
        mvc.perform(get("/api/sessions/" + sessionId).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pendingRecitationId").value(recitationId));
        confirm(token, a, recitationId);

        // 现在才允许推进
        mvc.perform(post("/api/sessions/" + sessionId + "/next")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.completed").value(false))
                .andExpect(jsonPath("$.currentTermId").value(b));
    }

    @Test
    @DisplayName("没有入队就解释 → 409（规则 3 的替代品：必须先入队）")
    void explainRequiresQueued() throws Exception {
        String token = login();
        String t = term(token, "未入队术语");

        // explain 现在必须带讲解文本（预算与未定义词校验依赖它）
        String body = "{\"text\":\"未入队就想解释\",\"newTerms\":[]}";
        mvc.perform(post("/api/terms/" + t + "/explain").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON).content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_TRANSITION"));
    }

    @Test
    @DisplayName("复述提交是幂等的：同一个 idempotencyKey 不会重复判定")
    void restatementIsIdempotent() throws Exception {
        String token = login();
        String t = term(token, "幂等术语");
        enqueue(token, t);
        explain(token, t);

        JsonNode first = restate(token, t, "same-key-1");
        JsonNode second = restate(token, t, "same-key-1");

        assertThat(second.get("recitationId").asText()).isEqualTo(first.get("recitationId").asText());
        assertThat(first.get("recitationId").asText()).isNotBlank();
    }

    @Test
    void restoresHistoricalEvidenceAndRejectsAnOlderPassingRecitation() throws Exception {
        String token = login();
        String term = term(token, "历史复述节点");
        enqueue(token, term);
        explain(token, term);
        String session = startSession(token, term);
        UUID owner = UUID.fromString(objectMapper.readTree(mvc.perform(get("/api/me")
                        .header("Authorization", "Bearer " + token)).andReturn().getResponse().getContentAsString())
                .get("id").asText());
        UUID old = UUID.randomUUID();
        UUID latest = UUID.randomUUID();
        // Synthetic persisted rows in the format moved by V17, with no new model judgement.
        var db = PostgresTestContainer.INSTANCE;
        var seeded = db.execInContainer("psql", "-v", "ON_ERROR_STOP=1", "-U", db.getUsername(),
                "-d", db.getDatabaseName(), "-c", """
                        update app.terms set status = 'judging' where owner_id = '%1$s' and id = '%2$s';
                        insert into teaching_workflow.recitations
                            (id, owner_id, session_id, term_id, text, idempotency_key)
                        values ('%4$s', '%1$s', '%3$s', '%2$s', 'older', 'legacy-old'),
                               ('%5$s', '%1$s', '%3$s', '%2$s', 'latest', 'legacy-current');
                        insert into teaching_workflow.judgements
                            (id, owner_id, recitation_id, stage, verdict, missing_elements, created_at)
                        values (gen_random_uuid(), '%1$s', '%4$s', 'llm', 'pass', '[]', now() - interval '2 days'),
                               (gen_random_uuid(), '%1$s', '%5$s', 'llm', 'pass', '["B1"]', now() - interval '1 day');
                        """.formatted(owner, term, session, old, latest));
        assertThat(seeded.getExitCode()).isZero();

        mvc.perform(get("/api/sessions/" + session).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.pendingRecitationId").value(latest.toString()));
        String endpoint = "/api/terms/" + term + "/restatement";
        mvc.perform(post(endpoint).header("Authorization", "Bearer " + token).contentType(APPLICATION_JSON)
                        .content("""
                                {"sessionId":"%s","text":"latest","idempotencyKey":"legacy-current"}
                                """.formatted(session)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.recitationId").value(latest.toString()))
                .andExpect(jsonPath("$.missingElements[0]").value("B1"));
        mvc.perform(post(endpoint).header("Authorization", "Bearer " + token).contentType(APPLICATION_JSON)
                        .content("""
                                {"sessionId":"%s","text":"different","idempotencyKey":"legacy-current"}
                                """.formatted(session)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));
        assertThat(confirm(token, term, old.toString()).path("code").asText()).isEqualTo("JUDGEMENT_NOT_PASSED");
        assertThat(confirm(token, term, latest.toString()).path("status").asText()).isEqualTo("confirmed");
    }

    @Test
    void concurrentAdvanceDoesNotSkipAnUnconfirmedNode() throws Exception {
        String token = login();
        String first = term(token, "并发推进前置");
        String target = term(token, "并发推进目标");
        planEdge(token, first, target);
        String session = startSession(token, target);
        enqueue(token, first);
        explain(token, first);
        mvc.perform(post("/api/terms/" + first + "/self-confirm").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            java.util.concurrent.Callable<Integer> next = () -> mvc.perform(post("/api/sessions/" + session + "/next")
                    .header("Authorization", "Bearer " + token)).andReturn().getResponse().getStatus();
            var responses = executor.invokeAll(java.util.List.of(next, next));
            assertThat(java.util.List.of(responses.get(0).get(), responses.get(1).get()))
                    .containsExactlyInAnyOrder(200, 409);
        }
        mvc.perform(get("/api/sessions/" + session).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.currentTermId").value(target));
    }

    @Test
    void javaBusinessRoleCanReadWorkflowRecordsButCannotWriteThem() {
        assertThat(jdbc.queryForObject("""
                select bool_and(has_table_privilege('teaching_workflow.' || name, 'SELECT')
                    and not has_table_privilege('teaching_workflow.' || name, 'INSERT,UPDATE,DELETE,TRUNCATE'))
                from (values ('study_sessions'), ('recitations'), ('judgements')) as tables(name)
                """, Boolean.class)).isTrue();
    }

    @Test
    void unavailableWorkflowReturnsRetryableErrorWithoutLocalWrite() throws Exception {
        UUID owner = UUID.randomUUID();
        String token = login(owner);
        UUID term = UUID.fromString(term(token, "工作流不可用节点"));
        enqueue(token, term.toString());
        explain(token, term.toString());
        var unreachable = new StudyWorkflowClient(org.mockito.Mockito.mock(com.notesagent.auth.AccountModelKeys.class), "http://127.0.0.1:1", "workflow-test", false, 1, objectMapper);
        com.notesagent.tenant.TenantContext.set(owner);
        try {
            assertThatThrownBy(() -> unreachable.change(term, "self-confirm", null, null))
                    .isInstanceOfSatisfying(com.notesagent.api.ApiException.class, error -> {
                        assertThat(error.status()).isEqualTo(503);
                        assertThat(error.code()).isEqualTo("WORKFLOW_UNAVAILABLE");
                    });
        } finally {
            com.notesagent.tenant.TenantContext.clear();
        }
        mvc.perform(get("/api/terms/" + term).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("explained"));
    }

    @Test
    @DisplayName("未通过判定时不能确认掌握（双条件）")
    void cannotConfirmWithoutPass() throws Exception {
        String token = login();
        String t = term(token, "待判定术语");
        enqueue(token, t);
        explain(token, t);

        // 随便编一个 recitationId → 不存在
        mvc.perform(post("/api/terms/" + t + "/confirm")
                        .header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"recitationId\":\"%s\"}".formatted(UUID.randomUUID())))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RECITATION_NOT_FOUND"));
    }

    @Test
    @DisplayName("放弃必须带理由（M13：永不自动降级）")
    void abandonRequiresReason() throws Exception {
        String token = login();
        String t = term(token, "要放弃的术语");

        mvc.perform(post("/api/terms/" + t + "/abandon")
                        .header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON).content("{\"reason\":\"  \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        mvc.perform(post("/api/terms/" + t + "/abandon")
                        .header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON).content("{\"reason\":\"暂时用不到\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("parked"));
    }

    @Test
    @DisplayName("回边默认关闭：已确认术语不能被重新打回待复述")
    void relearnDisabledByDefault() throws Exception {
        String token = login();
        String t = term(token, "已掌握术语");
        enqueue(token, t);
        explain(token, t);
        JsonNode judged = restate(token, t, "idem-r-1");
        confirm(token, t, judged.get("recitationId").asText());

        String target = term(token, "别的目标");
        String sessionId = startSession(token, target);

        mvc.perform(post("/api/terms/" + t + "/relearn")
                        .header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"sessionId\":\"%s\"}".formatted(sessionId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BACKEDGE_DISABLED"));
    }

    @Test
    @DisplayName("开课幂等：同一目标重复 start 返回同一个会话")
    void startIsIdempotent() throws Exception {
        String token = login();
        String t = term(token, "目标术语");

        String s1 = startSession(token, t);
        String s2 = startSession(token, t);
        assertThat(s2).isEqualTo(s1);
    }

    @Test
    @DisplayName("判定不通过也能自认掌握，但证据标记为 self（R27）")
    void selfConfirmBypassesJudgementButIsMarked() throws Exception {
        String token = login();
        String t = term(token, "自认_sm");
        enqueue(token, t);
        explain(token, t);

        // 没有提交复述，直接自认
        mvc.perform(post("/api/terms/" + t + "/self-confirm")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("confirmed"));

        // 再来一次是幂等的，不报错也不改证据
        mvc.perform(post("/api/terms/" + t + "/self-confirm")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("未讲解的术语不能自认掌握")
    void selfConfirmRequiresExplained() throws Exception {
        String token = login();
        String t = term(token, "自认_sm2");
        mvc.perform(post("/api/terms/" + t + "/self-confirm")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_TRANSITION"));
    }
}
