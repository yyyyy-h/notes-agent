package com.notesagent.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notesagent.auth.PasswordHasher;
import com.notesagent.auth.UserRepository;
import com.notesagent.support.PythonWorkflowTestContainer;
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

/** 多会话：持久化、标题自动生成、跨用户隔离。 */
@SpringBootTest
@AutoConfigureMockMvc
class ConversationTest {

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
    private com.notesagent.tenant.TenantAwareJdbc tenantJdbc;

    @Autowired
    private ConversationRepository conversations;

    @Autowired
    private com.notesagent.study.LearningPreferences.Store preferences;
    @Autowired
    private com.notesagent.study.LearningPreferenceEvidence learningEvidence;
    @Autowired
    private com.notesagent.study.SessionRepository studySessions;
    @Autowired
    private com.notesagent.study.StudyWorkflowClient workflow;
    @Autowired
    private com.notesagent.terms.TermRepository terms;
    @Autowired
    private com.notesagent.study.StudyDataAccess studyData;
    @Autowired
    private com.notesagent.ask.AskService studyAnswers;

    @Test
    void sendsFormalTurnsThroughTheSameGatewayAndKeepsTheSessionPosition() throws Exception {
        UUID owner = UUID.randomUUID();
        UUID conversation = UUID.fromString(createConversation(login(owner)));
        UUID term = UUID.randomUUID();
        terms.insertTerm(term, owner);
        terms.insertName(UUID.randomUUID(), owner, term, "线程", "线程", "canonical");
        UUID session;
        com.notesagent.tenant.TenantContext.set(owner);
        try {
            session = UUID.fromString(workflow.start(term).get("sessionId").toString());
        } finally {
            com.notesagent.tenant.TenantContext.clear();
        }
        conversations.setStudyState(owner, conversation, session, null);
        conversations.appendMessage(owner, conversation, UUID.randomUUID(), "you", "线程和进程有什么关系", null);

        var received = new java.util.concurrent.atomic.AtomicReference<JsonNode>();
        var hasPrerequisiteGrant = new java.util.concurrent.atomic.AtomicBoolean();
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/teaching/dialogue", exchange -> {
            try (exchange) {
                received.set(objectMapper.readTree(exchange.getRequestBody()));
                hasPrerequisiteGrant.set(exchange.getRequestHeaders().getFirst("X-Prerequisite-Capability") != null);
                byte[] response = """
                        {"action":"reply","answer":"线程属于进程。",
                         "discussion":{"originalQuestion":"线程和进程有什么关系"},"usage":[]}
                        """.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        com.notesagent.tenant.TenantContext.set(owner);
        try {
            var gateway = new DialogueService(preferences, learningEvidence, conversations, objectMapper, studyData,
                    studySessions, studyAnswers, true, "http://127.0.0.1:" + server.getAddress().getPort(), 3, "test-token");
            var reply = gateway.respond(conversation, session, "线程和进程有什么关系");
            assertThat(reply).containsEntry("answer", "线程属于进程。");
            assertThat(received.get().at("/studyNode/name").asText()).isEqualTo("线程");
            assertThat(received.get().at("/studyNode/phase").asText()).isEqualTo("unknown");
            assertThat(received.get().has("materials")).isFalse();
            assertThat(hasPrerequisiteGrant.get()).isTrue();
            assertThat(studySessions.find(owner, session).orElseThrow().currentTermId()).isEqualTo(term);
            assertThat(conversations.messages(owner, conversation, 10).getLast().content()).isEqualTo("线程属于进程。");
        } finally {
            com.notesagent.tenant.TenantContext.clear();
            server.stop(0);
        }
    }

    @Test
    void preferenceSuggestionsRequireIndependentCurrentEvidenceAndDoNotChangeSavedPreferences() throws Exception {
        UUID owner = UUID.randomUUID();
        String token = login(owner);
        UUID first = UUID.fromString(createConversation(token));
        UUID second = UUID.fromString(createConversation(token));
        String quote = "先看整体让我理清了关系";
        var positive = new com.notesagent.study.LearningPreferenceEvidence.Signal("overview_first", true, quote);
        for (UUID conv : java.util.List.of(first, first, second)) {
            UUID message = UUID.randomUUID();
            conversations.appendMessage(owner, conv, message, "you", quote, null);
            learningEvidence.record(owner, conv, message, quote, positive);
            if (conv.equals(first)) assertThat(learningEvidence.suggestions(owner)).isEmpty();
        }
        String path = "/api/learning-preferences/suggestions";
        mvc.perform(get(path).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].conversations").value(2))
                .andExpect(jsonPath("$[0].field").value("structure"))
                .andExpect(jsonPath("$[0].evidence[0]").value(quote));
        assertThat(preferences.read(owner).structure()).isEmpty();
        mvc.perform(get(path).header("Authorization", "Bearer " + login()))
                .andExpect(status().isOk()).andExpect(jsonPath("$").isEmpty());
        UUID update = UUID.randomUUID();
        String latest = "先看整体反而看不懂";
        conversations.appendMessage(owner, first, update, "you", latest, null);
        learningEvidence.record(owner, first, update, latest,
                new com.notesagent.study.LearningPreferenceEvidence.Signal("overview_first", false, latest));
        assertThat(learningEvidence.suggestions(owner)).isEmpty();
    }

    @Test
    void explicitlySavedPreferencesAreAccountScopedAndCanBeCleared() throws Exception {
        UUID owner = UUID.randomUUID();
        String token = login(owner);
        String path = "/api/learning-preferences";
        mvc.perform(get(path).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.structure").value(""));
        mvc.perform(put(path).header("Authorization", "Bearer " + token).contentType(APPLICATION_JSON)
                        .content("{\"structure\":\"先看知识地图\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.structure").value("先看知识地图"));
        createConversation(token);
        createConversation(token);
        var facts = new java.util.HashMap<String, Object>();
        preferences.addTo(owner, facts);
        assertThat(facts).containsKey("learning_preferences");
        mvc.perform(get(path).header("Authorization", "Bearer " + login()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.structure").value(""));
        mvc.perform(put(path).header("Authorization", "Bearer " + token).contentType(APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.structure").value(""));
        facts.clear();
        preferences.addTo(owner, facts);
        assertThat(facts).isEmpty();
    }

    private String login() throws Exception {
        return login(UUID.randomUUID());
    }

    private String login(UUID ownerId) throws Exception {
        String username = "cv_" + UUID.randomUUID().toString().substring(0, 8);
        users.insert(ownerId, username, hasher.hash(PASSWORD));
        MvcResult r = mvc.perform(post("/api/auth/login").contentType(APPLICATION_JSON)
                        .content("{\"username\":\"%s\",\"password\":\"%s\"}".formatted(username, PASSWORD)))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString()).get("token").asText();
    }

    private String createConversation(String token) throws Exception {
        MvcResult r = mvc.perform(post("/api/conversations")
                        .header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString()).get("id").asText();
    }

    @Test
    void dialogueReplyOnlyCommitsAgainstTheCheckpointItRead() throws Exception {
        UUID owner = UUID.randomUUID();
        UUID conversation = UUID.fromString(createConversation(login(owner)));
        UUID original = UUID.randomUUID();
        UUID newer = UUID.randomUUID();
        String meta = "{\"discussion\":{\"intent\":\"current\"}}";

        assertThat(conversations.appendDialogueMessage(owner, conversation, null, original, "draft", meta)).isTrue();
        conversations.appendMessage(owner, conversation, UUID.randomUUID(), "you", "change", null);
        assertThat(conversations.appendDialogueMessage(owner, conversation, original, newer, "updated", meta)).isTrue();
        assertThat(conversations.appendDialogueMessage(owner, conversation, original, UUID.randomUUID(),
                "stale", meta)).isFalse();
        assertThat(conversations.messages(owner, conversation, 10)).extracting(ConversationRepository.Message::content)
                .containsExactly("draft", "change", "updated");
    }

    private void append(String token, String id, String role, String content) throws Exception {
        mvc.perform(post("/api/conversations/" + id + "/messages")
                        .header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                java.util.Map.of("role", role, "content", content))))
                .andExpect(status().isOk());
    }

    @Test
    void dialogueHistoryKeepsFullMessagesAcrossTheOldRowLimit() throws Exception {
        UUID ownerId = UUID.randomUUID();
        UUID conversation = UUID.fromString(createConversation(login(ownerId)));
        String content = "完整讲解".repeat(1200);
        tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update("""
                insert into app.conversation_messages (id, conversation_id, owner_id, role, content)
                select gen_random_uuid(), ?, ?, 'agent', ? from generate_series(1, 40)
                """, conversation, ownerId, content));
        assertThat(conversations.messagesForDialogue(ownerId, conversation))
                .hasSize(40)
                .allSatisfy(message -> assertThat(message.content()).isEqualTo(content));
    }

    @Test
    @DisplayName("新建对话 → 追加消息 → 读回来顺序一致")
    void persistsMessages() throws Exception {
        String token = login();
        String id = createConversation(token);

        append(token, id, "you", "我想学线程");
        append(token, id, "agent", "线程是进程内部的执行单元…");

        MvcResult r = mvc.perform(get("/api/conversations/" + id + "/messages")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn();
        JsonNode items = objectMapper.readTree(r.getResponse().getContentAsString()).get("items");
        assertThat(items.size()).isEqualTo(2);
        assertThat(items.get(0).get("role").asText()).isEqualTo("you");
        assertThat(items.get(0).get("content").asText()).isEqualTo("我想学线程");
        assertThat(items.get(1).get("role").asText()).isEqualTo("agent");
    }

    @Test
    @DisplayName("第一条用户消息自动成为对话标题")
    void autoTitle() throws Exception {
        String token = login();
        String id = createConversation(token);
        append(token, id, "you", "我想学求导");

        MvcResult r = mvc.perform(get("/api/conversations")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn();
        JsonNode list = objectMapper.readTree(r.getResponse().getContentAsString()).get("items");
        assertThat(list.get(0).get("title").asText()).isEqualTo("我想学求导");
        assertThat(list.get(0).get("messageCount").asInt()).isEqualTo(1);
    }

    @Test
    @DisplayName("meta 能存 JSON（路径卡这类结构化消息）")
    void storesMeta() throws Exception {
        String token = login();
        String id = createConversation(token);

        mvc.perform(post("/api/conversations/" + id + "/messages")
                        .header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"role\":\"plan\",\"content\":\"路径\",\"meta\":{\"goal\":\"线程\"}}"))
                .andExpect(status().isOk());

        MvcResult r = mvc.perform(get("/api/conversations/" + id + "/messages")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn();
        JsonNode item = objectMapper.readTree(r.getResponse().getContentAsString()).get("items").get(0);
        assertThat(item.get("role").asText()).isEqualTo("plan");
        assertThat(item.get("meta").asText()).contains("线程");
    }

    @Test
    @DisplayName("别人的对话读不到、删不掉（跨用户隔离）")
    void isolatesAcrossUsers() throws Exception {
        String alice = login();
        String bob = login();
        String aliceConv = createConversation(alice);
        append(alice, aliceConv, "you", "alice 的秘密");

        mvc.perform(get("/api/conversations/" + aliceConv + "/messages")
                        .header("Authorization", "Bearer " + bob))
                .andExpect(status().isNotFound());

        mvc.perform(delete("/api/conversations/" + aliceConv)
                        .header("Authorization", "Bearer " + bob))
                .andExpect(status().isNotFound());

        // alice 自己还能读
        mvc.perform(get("/api/conversations/" + aliceConv + "/messages")
                        .header("Authorization", "Bearer " + alice))
                .andExpect(status().isOk());
    }

    @Test
    void createsConversationFromOwnedNoteAndPersistsExcerpt() throws Exception {
        String alice = login();
        String bob = login();
        MvcResult note = mvc.perform(post("/api/notes")
                        .header("Authorization", "Bearer " + alice)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"title":"并发笔记","body":"导言。线程是进程中的执行单元。"}
                                """))
                .andExpect(status().isOk()).andReturn();
        String noteId = objectMapper.readTree(note.getResponse().getContentAsString()).get("id").asText();
        String excerpt = "线程是进程中的执行单元。";
        String source = objectMapper.writeValueAsString(java.util.Map.of("noteId", noteId, "excerpt", excerpt));
        mvc.perform(post("/api/conversations").header("Authorization", "Bearer " + bob)
                        .contentType(APPLICATION_JSON).content(source))
                .andExpect(status().isNotFound());

        MvcResult created = mvc.perform(post("/api/conversations").header("Authorization", "Bearer " + alice)
                        .contentType(APPLICATION_JSON).content(source))
                .andExpect(status().isOk()).andReturn();
        String id = objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asText();
        mvc.perform(get("/api/conversations/" + id).header("Authorization", "Bearer " + alice))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.noteSource.noteId").value(noteId))
                .andExpect(jsonPath("$.noteSource.excerpt").value(excerpt));
        mvc.perform(get("/api/conversations/" + id + "/messages").header("Authorization", "Bearer " + alice))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].content").value(excerpt));
    }

    @Test
    void loadsNewestMessagesInChronologicalOrder() throws Exception {
        String token = login();
        String id = createConversation(token);
        UUID conversationId = UUID.fromString(id);
        MvcResult me = mvc.perform(get("/api/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn();
        UUID ownerId = UUID.fromString(
                objectMapper.readTree(me.getResponse().getContentAsString()).get("id").asText());
        tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update("""
                insert into app.conversation_messages (id, conversation_id, owner_id, role, content, created_at)
                select gen_random_uuid(), ?, ?, 'you', n::text, now() + n * interval '1 second'
                from generate_series(1, 501) n
                """, conversationId, ownerId));
        mvc.perform(get("/api/conversations/" + id + "/messages").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(500))
                .andExpect(jsonPath("$.items[0].content").value("2"))
                .andExpect(jsonPath("$.items[499].content").value("501"));
    }

    @Test
    void persistsPlanCancellation() throws Exception {
        String token = login();
        String id = createConversation(token);
        MvcResult created = mvc.perform(post("/api/conversations/" + id + "/messages")
                        .header("Authorization", "Bearer " + token).contentType(APPLICATION_JSON)
                        .content("""
                                {"role":"plan","content":"路径","meta":{"goal":"线程","state":"pending"}}
                                """))
                .andExpect(status().isOk()).andReturn();
        String messageId = objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asText();
        mvc.perform(patch("/api/conversations/" + id + "/messages/" + messageId + "/plan-state")
                        .header("Authorization", "Bearer " + token).contentType(APPLICATION_JSON).content("{}"))
                .andExpect(status().isNoContent());
        MvcResult history = mvc.perform(get("/api/conversations/" + id + "/messages")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn();
        JsonNode message = objectMapper.readTree(history.getResponse().getContentAsString()).get("items").get(0);
        assertThat(objectMapper.readTree(message.get("meta").asText()).get("state").asText())
                .isEqualTo("cancelled");
    }

    @Test
    @DisplayName("重命名与删除")
    void renameAndDelete() throws Exception {
        String token = login();
        String id = createConversation(token);

        mvc.perform(patch("/api/conversations/" + id)
                        .header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON).content("{\"title\":\"线程与进程\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("线程与进程"));

        mvc.perform(delete("/api/conversations/" + id)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/conversations/" + id + "/messages")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("未知角色被拒")
    void rejectsUnknownRole() throws Exception {
        String token = login();
        String id = createConversation(token);
        mvc.perform(post("/api/conversations/" + id + "/messages")
                        .header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"role\":\"robot\",\"content\":\"hi\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_ROLE"));
    }
}
