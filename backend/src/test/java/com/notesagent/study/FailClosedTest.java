package com.notesagent.study;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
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

/**
 * fail-closed 验证（D6）：**没有真实判定服务时，系统必须卡住，而不是放行**。
 *
 * <p>这里刻意不注入任何判定桩，走生产默认的 {@code BlockedJudge}。
 * 如果哪天有人为了"让流程跑通"把默认实现改成 pass，这个测试会立刻红。
 */
@SpringBootTest
@AutoConfigureMockMvc
class FailClosedTest {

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
        String username = "fc_" + UUID.randomUUID().toString().substring(0, 8);
        users.insert(UUID.randomUUID(), username, hasher.hash(PASSWORD));
        MvcResult r = mvc.perform(post("/api/auth/login").contentType(APPLICATION_JSON)
                        .content("{\"username\":\"%s\",\"password\":\"%s\"}".formatted(username, PASSWORD)))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString()).get("token").asText();
    }

    @Test
    @DisplayName("判定服务未接入 → 复述被阻塞（blocked），且状态机不推进")
    void judgementBlocksByDefault() throws Exception {
        String token = login();

        MvcResult tr = mvc.perform(post("/api/terms").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON).content("{\"name\":\"无判定术语\"}"))
                .andExpect(status().isOk()).andReturn();
        String termId = objectMapper.readTree(tr.getResponse().getContentAsString()).get("id").asText();

        mvc.perform(post("/api/queue").header("Authorization", "Bearer " + token)
                .contentType(APPLICATION_JSON).content("{\"termId\":\"%s\"}".formatted(termId)));

        mvc.perform(post("/api/terms/" + termId + "/explain")
                        .header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"text\":\"理解说明\",\"newTerms\":[]}"))
                .andExpect(status().isOk());

        MvcResult rr = mvc.perform(post("/api/terms/" + termId + "/restatement")
                        .header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"text\":\"随便说一句\",\"idempotencyKey\":\"fc-key-1\"}"))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode body = objectMapper.readTree(rr.getResponse().getContentAsString());
        assertThat(body.get("status").asText())
                .as("判定不可用时应进入 blocked，而不是 judging")
                .isEqualTo("blocked");

        // 阻塞状态下确认必须被拒
        mvc.perform(post("/api/terms/" + termId + "/confirm")
                        .header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"recitationId\":\"%s\"}".formatted(body.get("recitationId").asText())))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("阻塞后可重试回到 explained（但判定仍会再次阻塞）")
    void retryFromBlockedReturnsToExplained() throws Exception {
        String token = login();

        MvcResult tr = mvc.perform(post("/api/terms").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON).content("{\"name\":\"重试术语\"}"))
                .andExpect(status().isOk()).andReturn();
        String termId = objectMapper.readTree(tr.getResponse().getContentAsString()).get("id").asText();

        mvc.perform(post("/api/queue").header("Authorization", "Bearer " + token)
                .contentType(APPLICATION_JSON).content("{\"termId\":\"%s\"}".formatted(termId)));
        mvc.perform(post("/api/terms/" + termId + "/explain")
                .header("Authorization", "Bearer " + token)
                .contentType(APPLICATION_JSON)
                .content("{\"text\":\"理解说明2\",\"newTerms\":[]}"));

        mvc.perform(post("/api/terms/" + termId + "/restatement")
                        .header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"text\":\"复述内容\",\"idempotencyKey\":\"fc-key-2\"}"))
                .andExpect(jsonPath("$.status").value("blocked"));

        mvc.perform(post("/api/terms/" + termId + "/retry")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("explained"));
    }
}
