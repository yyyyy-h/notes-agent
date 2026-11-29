package com.notesagent.notes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 笔记本：分层、计数、按笔记本过滤、删除后笔记回到"未分类"。
 */
@SpringBootTest
@AutoConfigureMockMvc
class NotebookTest {

    private static final String PASSWORD = "correct-horse-1";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        PostgresTestContainer.registerProperties(registry);
    }

    @Autowired
    private MockMvc mvc;
    @Autowired
    private UserRepository users;
    @Autowired
    private PasswordHasher hasher;
    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private NoteRepository notes;

    private String login() throws Exception {
        return login(UUID.randomUUID());
    }

    private String login(UUID ownerId) throws Exception {
        String username = "nb_" + UUID.randomUUID().toString().substring(0, 8);
        users.insert(ownerId, username, hasher.hash(PASSWORD));
        MvcResult r = mvc.perform(post("/api/auth/login").contentType(APPLICATION_JSON)
                        .content("{\"username\":\"%s\",\"password\":\"%s\"}"
                                .formatted(username, PASSWORD)))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString()).get("token").asText();
    }

    private String createNotebook(String token, String name) throws Exception {
        MvcResult r = mvc.perform(post("/api/notebooks").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"name\":\"%s\"}".formatted(name)))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString()).get("id").asText();
    }

    private void createNote(String token, String title, String notebookId) throws Exception {
        mvc.perform(post("/api/notes").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"title\":\"%s\",\"body\":\"x\",\"notebookId\":%s}"
                                .formatted(title,
                                        notebookId == null ? "null" : "\"" + notebookId + "\"")))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("笔记进笔记本后，按笔记本过滤只返回它")
    void notesAreFiledUnderNotebook() throws Exception {
        String token = login();
        String nb = createNotebook(token, "人际沟通");
        createNote(token, "对话开场", nb);
        createNote(token, "未分类的笔记", null);

        mvc.perform(get("/api/notes?notebookId=" + nb).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].title").value("对话开场"));

        mvc.perform(get("/api/notes?unfiled=true").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].title").value("未分类的笔记"));
    }

    @Test
    @DisplayName("笔记本列表带笔记数")
    void listCountsNotes() throws Exception {
        String token = login();
        String nb = createNotebook(token, "Agent 技术");
        createNote(token, "RAG", nb);
        createNote(token, "LightRAG", nb);

        mvc.perform(get("/api/notebooks").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].name").value("Agent 技术"))
                .andExpect(jsonPath("$.items[0].noteCount").value(2));
    }

    @Test
    void agentCategoryIncludesOldAssignmentsAndExcludesDeletedNotes() throws Exception {
        UUID owner = UUID.randomUUID();
        String token = login(owner);
        String other = login();
        UUID note = UUID.randomUUID();
        String notebook = createNotebook(token, "个人笔记");
        createNote(token, "手写笔记", notebook);
        notes.insertDraft(note, owner, "Agent 笔记", "正文", null, "{}", "{}");
        notes.markActive(owner, note);
        notes.moveToNotebook(owner, note, UUID.fromString(notebook));

        mvc.perform(get("/api/notes?agentGenerated=true").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(note.toString()));
        mvc.perform(get("/api/notes?notebookId=" + notebook).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].source").value("user"));
        mvc.perform(get("/api/notebooks").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.agentCount").value(1))
                .andExpect(jsonPath("$.items[0].noteCount").value(1));
        mvc.perform(delete("/api/notes/" + note).header("Authorization", "Bearer " + other))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/notes/" + note).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        mvc.perform(get("/api/notes?agentGenerated=true").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/notebooks").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.agentCount").value(0));
    }

    @Test
    @DisplayName("删除笔记本：笔记移到未分类，不消失")
    void deletingNotebookKeepsNotes() throws Exception {
        String token = login();
        String nb = createNotebook(token, "临时本");
        createNote(token, "重要笔记", nb);

        mvc.perform(delete("/api/notebooks/" + nb).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());

        mvc.perform(get("/api/notes?unfiled=true").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].title").value("重要笔记"));
    }

    @Test
    @DisplayName("同一用户不能建重名笔记本")
    void duplicateNameRejected() throws Exception {
        String token = login();
        createNotebook(token, "重名");
        mvc.perform(post("/api/notebooks").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON).content("{\"name\":\"重名\"}"))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("移动笔记到另一个笔记本")
    void moveNoteBetweenNotebooks() throws Exception {
        String token = login();
        String a = createNotebook(token, "A 本");
        String b = createNotebook(token, "B 本");
        createNote(token, "会移动的笔记", a);

        MvcResult list = mvc.perform(get("/api/notes?notebookId=" + a)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn();
        String noteId = objectMapper.readTree(list.getResponse().getContentAsString())
                .get("items").get(0).get("id").asText();

        mvc.perform(patch("/api/notes/" + noteId + "/notebook")
                        .header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"notebookId\":\"" + b + "\"}"))
                .andExpect(status().isOk());

        mvc.perform(get("/api/notes?notebookId=" + b).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1));
        assertThat(objectMapper.readTree(
                        mvc.perform(get("/api/notes?notebookId=" + a)
                                        .header("Authorization", "Bearer " + token))
                                .andReturn().getResponse().getContentAsString())
                .get("total").asInt()).isZero();
    }
}
