package com.notesagent.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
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

/** 多会话：持久化、标题自动生成、跨用户隔离。 */
@SpringBootTest
@AutoConfigureMockMvc
class ConversationTest {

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
    private com.notesagent.tenant.TenantAwareJdbc tenantJdbc;

    @Autowired
    private ConversationRepository conversations;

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
