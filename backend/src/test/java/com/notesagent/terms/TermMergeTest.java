package com.notesagent.terms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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

/** 别名登记与安全合并（S2）。 */
@SpringBootTest
@AutoConfigureMockMvc
class TermMergeTest {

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
        String username = "mg_" + UUID.randomUUID().toString().substring(0, 8);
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

    @Test
    @DisplayName("合并：来源的规范名变成目标的别名，来源被归档（列表里看不到）")
    void mergeAddsAliasAndArchivesSource() throws Exception {
        String token = login();
        String target = term(token, "幂等");
        String source = term(token, "幂等性");

        mvc.perform(post("/api/terms/" + target + "/merge")
                        .header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"sourceTermId\":\"%s\"}".formatted(source)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("merged"))
                .andExpect(jsonPath("$.mergedFrom").value("幂等性"));

        // 目标现在有两个名字
        MvcResult r = mvc.perform(get("/api/terms/" + target)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn();
        assertThat(objectMapper.readTree(r.getResponse().getContentAsString())
                .get("names").toString()).contains("幂等").contains("幂等性");

        // 列表里只剩目标
        MvcResult list = mvc.perform(get("/api/terms").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn();
        assertThat(objectMapper.readTree(list.getResponse().getContentAsString())
                .get("total").asInt()).isEqualTo(1);
    }

    @Test
    @DisplayName("有依赖关系的术语不能被自动合并")
    void mergeRefusedWhenEdgesExist() throws Exception {
        String token = login();
        String a = term(token, "进程");
        String b = term(token, "线程");
        // 建一条计划边：进程 → 线程
        mvc.perform(post("/api/edges/plan").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"fromTermId\":\"%s\",\"toTermId\":\"%s\",\"type\":\"prerequisite\"}"
                                .formatted(a, b)))
                .andExpect(status().isOk());

        mvc.perform(post("/api/terms/" + a + "/merge")
                        .header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"sourceTermId\":\"%s\"}".formatted(b)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MERGE_HAS_EDGES"));
    }

    @Test
    @DisplayName("登记别名：重复登记幂等；已被别的术语占用则 409")
    void aliasBehaviour() throws Exception {
        String token = login();
        String idem = term(token, "幂等");
        term(token, "线程");

        mvc.perform(post("/api/terms/" + idem + "/aliases")
                        .header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"alias\":\"idempotency\"}"))
                .andExpect(status().isOk());

        // 重复登记同名别名：幂等（不报错）
        mvc.perform(post("/api/terms/" + idem + "/aliases")
                        .header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"alias\":\"idempotency\"}"))
                .andExpect(status().isOk());

        // 占用别人的名字：409
        mvc.perform(post("/api/terms/" + idem + "/aliases")
                        .header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"alias\":\"线程\"}"))
                .andExpect(status().isConflict());
    }
}
