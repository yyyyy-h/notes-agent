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
import com.notesagent.retrieval.Material;
import com.notesagent.retrieval.MaterialService;
import com.notesagent.support.PostgresTestContainer;
import com.notesagent.tenant.TenantContext;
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
 * 笔记检索（RAG 的检索侧）。
 *
 * <p>端到端路径：写笔记（自动建向量）→ 语义搜索命中 → 检索结果能变成"材料"喂给模型。
 */
@SpringBootTest(properties = {"embedding.enabled=true", "agent.enabled=true"})
@AutoConfigureMockMvc
@Import(NoteSearchTest.StubEmbedding.class)
class NoteSearchTest {

    /** 假嵌入：按关键字给出不同方向，够验证"能召回、能排序"。 */
    static class StubPort implements EmbeddingPort {
        @Override
        public Result embed(String text) {
            if (text.equals("词路离线测试")) throw new IllegalStateException("synthetic embedding outage");
            float[] v = new float[1024];
            if (text.contains("幂等")) {
                v[0] = 1f;
            } else if (text.contains("线程")) {
                v[1] = 1f;
            } else {
                v[2] = 1f;
            }
            return new Result(v, "stub", 1024);
        }

        @Override
        public boolean enabled() {
            return true;
        }
    }

    @TestConfiguration
    static class StubEmbedding {
        @Bean
        @Primary
        StubPort stubPort() {
            return new StubPort();
        }
    }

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
    private MaterialService materials;
    @Autowired
    private com.notesagent.study.StudyDataAccess studyData;
    @Autowired
    private com.notesagent.tenant.TenantAwareJdbc tenantJdbc;
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    private NoteIndexSummary summaries;

    private String token;
    private UUID ownerId;

    @Test
    void summarizesTheWholeLongNoteAndLetsTheAgentReadTheMatchedTail() throws Exception {
        login();
        String tail = "这篇笔记最后才提到幂等";
        String body = "其他内容。".repeat(460) + tail;
        org.mockito.Mockito.when(summaries.generate(ownerId, "长笔记", body)).thenReturn("末尾介绍幂等");
        createNote("长笔记", body);
        String header = "X-Study-Data-Capability";
        String id = null;
        for (int i = 0; i < 40 && id == null; i++) {
            try (var grant = studyData.allowNotes(ownerId)) {
                var result = mvc.perform(post("/internal/study-data/notes").header(header, grant.token())
                        .contentType(APPLICATION_JSON).content("{\"text\":\"幂等\"}"))
                        .andExpect(status().isOk()).andReturn();
                var item = objectMapper.readTree(result.getResponse().getContentAsByteArray()).path("materials").path(0);
                if (item.isObject() && !item.path("summary").asText("").isBlank()) {
                    id = item.path("noteId").asText();
                    assertThat(item.path("summary").asText()).isEqualTo("末尾介绍幂等");
                    assertThat(item.path("truncated").asBoolean()).isTrue();
                    assertThat(item.path("text").asText()).hasSize(1000).doesNotContain(tail);
                    var read = Map.of("notes", List.of(Map.of("noteId", id, "focus", tail)));
                    mvc.perform(post("/internal/study-data/notes/read").header(header, grant.token())
                                    .contentType(APPLICATION_JSON).content(objectMapper.writeValueAsString(read)))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$.notes[0].text", org.hamcrest.Matchers.containsString(tail)));
                }
            }
            if (id == null) Thread.sleep(50);
        }
        assertThat(id).isNotBlank();
        org.mockito.Mockito.verify(summaries).generate(ownerId, "长笔记", body);
    }

    @Test
    void revokingANoteBlocksPersonalMemoryAndARunningReadGrant() throws Exception {
        login();
        String auth = "Bearer " + token;
        var created = mvc.perform(post("/api/notes").header("Authorization", auth)
                .contentType(APPLICATION_JSON).content("{\"title\":\"近况\",\"body\":\"合成记录\"}"))
                .andExpect(status().isOk()).andReturn();
        String id = objectMapper.readTree(created.getResponse().getContentAsByteArray()).path("id").asText();
        String noteAccess = "/api/user-memory/notes/" + id;
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(noteAccess)
                .header("Authorization", auth).contentType(APPLICATION_JSON).content("{\"enabled\":true}"))
                .andExpect(status().isOk());
        var day = java.time.LocalDate.now(java.time.ZoneOffset.UTC);
        var confirmed = Map.of("kind", "recent", "content", "合成记忆", "observedOn", day.toString(), "sourceNoteId", id);
        mvc.perform(post("/api/user-memory").header("Authorization", auth).contentType(APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(confirmed)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.entries[0].sourceNoteId").value(id));
        var lookup = Map.of("scope", "personal", "range", Map.of("startDate", day.toString(),
                "endDate", day.plusDays(1).toString(), "field", "created", "timeZone", "UTC"));
        try (var grant = studyData.allowNotes(ownerId)) {
            mvc.perform(post("/internal/study-data/notes").header("X-Study-Data-Capability", grant.token())
                            .contentType(APPLICATION_JSON).content(objectMapper.writeValueAsString(lookup)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.materials[0].noteId").value(id))
                    .andExpect(jsonPath("$.recentMemory[0].content").value("合成记忆"));
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(noteAccess)
                    .header("Authorization", auth).contentType(APPLICATION_JSON).content("{\"enabled\":false}"))
                    .andExpect(status().isOk());
            mvc.perform(post("/internal/study-data/notes/read").header("X-Study-Data-Capability", grant.token())
                            .contentType(APPLICATION_JSON).content(objectMapper.writeValueAsString(
                                    Map.of("notes", List.of(Map.of("noteId", id))))))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.notes").isEmpty());
        }
        mvc.perform(get("/api/user-memory").header("Authorization", auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.entries").isEmpty());
    }

    @Test
    void dialogueDateSearchUsesLocalDayAndCanListUnindexedNotes() throws Exception {
        login();
        createNote("旧线程笔记", "线程在进程内执行。");
        createNote("当日线程笔记", "线程共享进程资源。");
        createNote("无索引笔记", "另一条当天创建的笔记。");
        tenantJdbc.inTenant(ownerId, jdbc -> {
            jdbc.update("""
                    update app.notes set created_at = case title
                        when '旧线程笔记' then timestamptz '2026-11-30 15:59:59+00'
                        when '当日线程笔记' then timestamptz '2026-11-30 16:00:00+00'
                        else timestamptz '2026-12-01 15:59:59+00' end,
                        updated_at = timestamptz '2026-12-01 16:00:00+00'
                    where owner_id = ?
                    """, ownerId);
            return jdbc.update("""
                    delete from app.note_embeddings where owner_id = ?
                      and note_id in (select id from app.notes where title = '无索引笔记')
                    """, ownerId);
        });
        String range = """
                "range":{"startDate":"2026-12-01","endDate":"2026-12-02",
                         "field":"created","timeZone":"Asia/Shanghai"}
                """;
        try (var grant = studyData.allowNotes(ownerId)) {
            mvc.perform(post("/internal/study-data/notes").header("X-Study-Data-Capability", grant.token())
                            .contentType(APPLICATION_JSON).content("{" + range + "}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.materials.length()").value(2))
                    .andExpect(jsonPath("$.materials[0].source").value("无索引笔记"))
                    .andExpect(jsonPath("$.materials[1].createdAt").value("2026-11-30T16:00:00Z"))
                    .andExpect(jsonPath("$.hasMore").value(false));
        }
        try (var grant = studyData.allowNotes(ownerId)) {
            mvc.perform(post("/internal/study-data/notes").header("X-Study-Data-Capability", grant.token())
                            .contentType(APPLICATION_JSON).content("{\"text\":\"线程\"," + range + "}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.materials.length()").value(1))
                    .andExpect(jsonPath("$.materials[0].source").value("当日线程笔记"));
        }
        try (var grant = studyData.allowNotes(ownerId)) {
            mvc.perform(post("/internal/study-data/notes").header("X-Study-Data-Capability", grant.token())
                            .contentType(APPLICATION_JSON).content("{" + range.replace("created", "updated") + "}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.materials").isEmpty());
        }
    }

    @Test
    void dialogueSearchHonorsAgentCountUpToTwenty() throws Exception {
        login();
        for (int i = 0; i < 21; i++) createNote("线程记录 " + i, "线程共享进程资源。");
        try (var grant = studyData.allowNotes(ownerId)) {
            var lookup = post("/internal/study-data/notes").header("X-Study-Data-Capability", grant.token())
                    .contentType(APPLICATION_JSON);
            mvc.perform(lookup.content("{\"text\":\"线程\",\"count\":21}"))
                    .andExpect(status().isBadRequest());
            mvc.perform(lookup.content("{\"text\":\"线程\",\"count\":20}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.materials.length()").value(20))
                    .andExpect(jsonPath("$.hasMore").value(true));
        }
    }

    @Test
    void dialogueGrantSearchesOnlyTheCurrentAccountAndCanBeUsedOnce() throws Exception {
        login();
        createNote("本账户线程笔记", "线程属于进程。");
        UUID reader = ownerId;
        login();
        createNote("其他账户线程笔记", "线程属于进程。");
        try (var grant = studyData.allowNotes(reader)) {
            var lookup = post("/internal/study-data/notes").header("X-Study-Data-Capability", grant.token())
                    .contentType(APPLICATION_JSON).content("{\"text\":\"线程\"}");
            mvc.perform(lookup).andExpect(status().isOk())
                    .andExpect(jsonPath("$.materials.length()").value(1))
                    .andExpect(jsonPath("$.materials[0].source").value("本账户线程笔记"));
            mvc.perform(lookup).andExpect(status().isUnauthorized());
        }
    }

    private String login() throws Exception {
        String username = "ns_" + UUID.randomUUID().toString().substring(0, 8);
        ownerId = UUID.randomUUID();
        users.insert(ownerId, username, hasher.hash(PASSWORD));
        MvcResult r = mvc.perform(post("/api/auth/login").contentType(APPLICATION_JSON)
                        .content("{\"username\":\"%s\",\"password\":\"%s\"}"
                                .formatted(username, PASSWORD)))
                .andExpect(status().isOk()).andReturn();
        token = objectMapper.readTree(r.getResponse().getContentAsString()).get("token").asText();
        return token;
    }

    @Test
    void mixesLexicalSemanticAndBothWithoutDuplicateMaterials() throws Exception {
        login();
        createNote("双路", "介绍 Atlas 系统");
        createNote("关键词", "幂等系统也使用 ATLAS");
        createNote("向量", "只有相似含义");
        try {
            TenantContext.set(ownerId);
            var hits = materials.indexedNotesForQuery("Atlas", 3, null);
            assertThat(hits.getFirst().source()).isEqualTo("双路");
            assertThat(hits).extracting(Material::source).containsExactlyInAnyOrder("双路", "关键词", "向量");
        } finally {
            TenantContext.clear();
        }
    }

    @Test
    void exactKeywordSurvivesAnEmbeddingOutage() throws Exception {
        login();
        createNote("测试", "这里有词路离线测试这个短语");
        try {
            TenantContext.set(ownerId);
            assertThat(materials.indexedNotesForQuery("词路离线测试", 2, null))
                    .extracting(Material::source).containsExactly("测试");
        } finally {
            TenantContext.clear();
        }
    }

    private void createNote(String title, String body) throws Exception {
        mvc.perform(post("/api/notes").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("title", title, "body", body))))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("写笔记后能被语义搜索命中（只命中相关的）")
    void searchHitsRelevantNote() throws Exception {
        login();
        createNote("幂等笔记", "<p>幂等：同一请求重复执行结果不变</p>");
        createNote("线程笔记", "<p>线程：进程内的执行流</p>");

        mvc.perform(get("/api/notes/search").param("q", "幂等是什么")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].title").value("幂等笔记"))
                .andExpect(jsonPath("$.items[0].source").value("user"))
                .andExpect(jsonPath("$.items[0].updatedAt").isNotEmpty())
                .andExpect(jsonPath("$.items[0].score").exists());
    }

    @Test
    @DisplayName("笔记正文的 HTML 标签不会污染检索结果摘要")
    void snippetStripsHtml() throws Exception {
        login();
        createNote("标签笔记", "<h2>标题</h2><p>正文内容</p>");

        MvcResult r = mvc.perform(get("/api/notes/search").param("q", "正文")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn();
        String snippet = objectMapper.readTree(r.getResponse().getContentAsString())
                .get("items").get(0).get("snippet").asText();
        assertThat(snippet).doesNotContain("<p>").doesNotContain("<h2>");
    }

    @Test
    @DisplayName("只有标题、图片或空白的笔记可命中检索，但不会成为模型参考材料")
    void blankSearchSnippetsDoNotBecomeMaterials() throws Exception {
        login();
        createNote("幂等图片", "<p><img src=\"/image.png\"></p>");
        createNote("幂等留白", "<p>&nbsp;　</p>");
        createNote("幂等正文", "<p>同一操作重复执行后结果相同</p>");

        mvc.perform(get("/api/notes/search").param("q", "幂等").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(3));
        try {
            TenantContext.set(ownerId);
            assertThat(materials.forQuery("幂等", 3)).extracting(Material::source).containsExactly("幂等正文");
        } finally {
            TenantContext.clear();
        }
    }

    @Test
    @DisplayName("检索结果能变成材料（低相似度的被过滤掉）")
    void materialsAreBuiltFromHits() throws Exception {
        login();
        try {
            createNote("幂等笔记", "<p>幂等：同一请求重复执行结果不变</p>");
            TenantContext.set(ownerId);
            List<Material> refs = materials.forQuery("幂等", 3);
            assertThat(refs).isNotEmpty();
            assertThat(refs.get(0).source()).isEqualTo("幂等笔记");
            // 相似度阈值：无关主题不会被当成材料
            assertThat(materials.forQuery("线程", 3))
                    .allSatisfy(m -> assertThat(m.source()).isNotEqualTo("幂等笔记"));
        } finally {
            TenantContext.clear();
        }
    }
}
