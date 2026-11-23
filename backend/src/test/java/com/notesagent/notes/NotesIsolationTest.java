package com.notesagent.notes;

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
import com.notesagent.tenant.TenantAwareJdbc;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 笔记双层隔离测试——本切片的核心验收。
 *
 * <p>两个层次分别验证：
 * <ul>
 *   <li><b>API 层</b>：B 拿自己的 token 读 A 的笔记，必须 404（连"存在"都不泄露）；</li>
 *   <li><b>数据库层</b>：**绕过应用层**（直接用不带 owner_id 条件的 SQL）也只能看到自己那行
 *       ——如果这条不成立，说明 RLS 是摆设，第一层一旦漏写就全线失守。</li>
 * </ul>
 */
@SpringBootTest
@AutoConfigureMockMvc
class NotesIsolationTest {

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
    private JdbcTemplate plainJdbc;

    @Autowired
    private TenantAwareJdbc tenantJdbc;

    private String username(String prefix) {
        return prefix + "_" + UUID.randomUUID().toString().substring(0, 8);
    }

    private UUID createUser(String name) {
        UUID id = UUID.randomUUID();
        users.insert(id, name, hasher.hash(PASSWORD));
        return id;
    }

    private String login(String name) throws Exception {
        MvcResult r = mvc.perform(post("/api/auth/login").contentType(APPLICATION_JSON)
                        .content("{\"username\":\"%s\",\"password\":\"%s\"}".formatted(name, PASSWORD)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString()).get("token").asText();
    }

    private String createNote(String token, String title) throws Exception {
        MvcResult r = mvc.perform(post("/api/notes")
                        .header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"title\":\"%s\",\"body\":\"正文\"}".formatted(title)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString()).get("id").asText();
    }

    @Test
    @DisplayName("API 层：B 读不到 A 的笔记，列表里也没有")
    void otherUserCannotReadNote() throws Exception {
        String aliceName = username("alice");
        String bobName = username("bob");
        createUser(aliceName);
        createUser(bobName);

        String alice = login(aliceName);
        String bob = login(bobName);

        String noteId = createNote(alice, "A 的私有笔记");

        // A 能读到
        mvc.perform(get("/api/notes/" + noteId).header("Authorization", "Bearer " + alice))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("A 的私有笔记"));

        // B 读同一条 → 404（不是 403：不泄露"存在"这一事实）
        mvc.perform(get("/api/notes/" + noteId).header("Authorization", "Bearer " + bob))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOTE_NOT_FOUND"));

        // B 改、删同样 404
        mvc.perform(patch("/api/notes/" + noteId).header("Authorization", "Bearer " + bob)
                        .contentType(APPLICATION_JSON).content("{\"title\":\"篡改\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/notes/" + noteId).header("Authorization", "Bearer " + bob))
                .andExpect(status().isNotFound());

        // B 的列表是空的
        mvc.perform(get("/api/notes").header("Authorization", "Bearer " + bob))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
    }

    @Test
    @DisplayName("数据库层：绕过应用层条件也读不到别人的行（RLS 真生效）")
    void rlsBlocksEvenWithoutOwnerFilter() throws Exception {
        String ownerName = username("owner");
        UUID ownerId = createUser(ownerName);
        String token = login(ownerName);
        createNote(token, "RLS 验证笔记");

        // 第一层被"故意漏写"：不带 owner_id 条件，直接在业务角色上查
        Long visibleWithoutTenant = plainJdbc.queryForObject(
                "select count(*) from app.notes", Long.class);
        assertThat(visibleWithoutTenant)
                .as("未设置 app.uid 时 RLS 必须返回 0 行")
                .isZero();

        // 带上租户上下文才看得到
        Long visibleAsOwner = tenantJdbc.inTenant(ownerId, jdbc ->
                jdbc.queryForObject("select count(*) from app.notes", Long.class));
        assertThat(visibleAsOwner).isEqualTo(1L);

        // 换一个租户：仍然 0 行
        Long visibleAsOther = tenantJdbc.inTenant(UUID.randomUUID(), jdbc ->
                jdbc.queryForObject("select count(*) from app.notes", Long.class));
        assertThat(visibleAsOther)
                .as("别人的租户上下文看不到这行")
                .isZero();
    }

    @Test
    @DisplayName("笔记 CRUD 正常：创建、列表、改、软删后不可见")
    void crudWorks() throws Exception {
        String name = username("crud");
        createUser(name);
        String token = login(name);

        String id = createNote(token, "原始标题");

        mvc.perform(get("/api/notes").header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.total").value(1));

        mvc.perform(patch("/api/notes/" + id).header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON).content("{\"title\":\"改过的标题\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("改过的标题"));

        mvc.perform(delete("/api/notes/" + id).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());

        mvc.perform(get("/api/notes/" + id).header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/notes").header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.total").value(0));
    }

    @Test
    @DisplayName("未登录访问笔记接口 → 401")
    void requiresAuth() throws Exception {
        mvc.perform(get("/api/notes")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/notes").contentType(APPLICATION_JSON).content("{\"title\":\"x\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("非法 JSON → 400 INVALID_JSON（不能兜底成 500）")
    void invalidJsonReturns400() throws Exception {
        String name = username("badjson");
        createUser(name);
        String token = login(name);

        mvc.perform(post("/api/notes").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON).content("这不是 JSON"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_JSON"));
    }

    @Test
    @DisplayName("标题为空 → 400 VALIDATION_FAILED")
    void rejectsBlankTitle() throws Exception {
        String name = username("valid");
        createUser(name);
        String token = login(name);

        MvcResult r = mvc.perform(post("/api/notes").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON).content("{\"title\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andReturn();
        JsonNode body = objectMapper.readTree(r.getResponse().getContentAsString());
        assertThat(body.get("code").asText()).isEqualTo("VALIDATION_FAILED");
    }
}
