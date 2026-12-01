package com.notesagent.review;

import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.hamcrest.Matchers.hasItem;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.notesagent.auth.PasswordHasher;
import com.notesagent.auth.UserRepository;
import com.notesagent.support.PythonWorkflowTestContainer;
import java.util.Map;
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
 * 复盘周报：数字必须可信（确定性统计，不调模型）。
 */
@SpringBootTest
@AutoConfigureMockMvc
class ReviewTest {

    private static final String PASSWORD = "correct-horse-1";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        PythonWorkflowTestContainer.registerProperties(registry);
    }

    @Autowired
    private MockMvc mvc;
    @Autowired
    private UserRepository users;
    @Autowired
    private PasswordHasher hasher;
    @Autowired
    private ObjectMapper objectMapper;

    private String login() throws Exception {
        String username = "rv_" + UUID.randomUUID().toString().substring(0, 8);
        users.insert(UUID.randomUUID(), username, hasher.hash(PASSWORD));
        MvcResult r = mvc.perform(post("/api/auth/login").contentType(APPLICATION_JSON)
                        .content("{\"username\":\"%s\",\"password\":\"%s\"}"
                                .formatted(username, PASSWORD)))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString()).get("token").asText();
    }

    private String term(String token, String name) throws Exception {
        MvcResult r = mvc.perform(post("/api/terms").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content("{\"name\":\"%s\"}".formatted(name)))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString()).get("id").asText();
    }

    @Test
    @DisplayName("周报统计：新学、掌握、笔记数都对；队列给出下一步")
    void weeklyCounts() throws Exception {
        String token = login();
        String learned = term(token, "周报_已学");
        String queued = term(token, "周报_待学");

        // 已学：入队 → 讲解 → 自认掌握
        mvc.perform(post("/api/queue").header("Authorization", "Bearer " + token)
                .contentType(APPLICATION_JSON).content("{\"termId\":\"%s\"}".formatted(learned)));
        mvc.perform(post("/api/terms/" + learned + "/explain")
                .header("Authorization", "Bearer " + token).contentType(APPLICATION_JSON)
                .content("{\"text\":\"讲解\",\"newTerms\":[]}"));
        mvc.perform(post("/api/terms/" + learned + "/self-confirm")
                .header("Authorization", "Bearer " + token));
        // 待学：只入队
        mvc.perform(post("/api/queue").header("Authorization", "Bearer " + token)
                .contentType(APPLICATION_JSON).content("{\"termId\":\"%s\"}".formatted(queued)));
        // 写一篇笔记
        mvc.perform(post("/api/notes").header("Authorization", "Bearer " + token)
                        .contentType(APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("title", "周报笔记", "body", "内容"))))
                .andExpect(status().isOk());

        mvc.perform(get("/api/review/weekly").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.newTerms").isArray())
                .andExpect(jsonPath("$.newTerms").value(hasItem("周报_已学")))
                .andExpect(jsonPath("$.masteredThisWeek").value(hasItem("周报_已学")))
                .andExpect(jsonPath("$.stats.explanations").value(1))
                .andExpect(jsonPath("$.stats.notesAdded").value(1))
                .andExpect(jsonPath("$.nextUp[0]").value("周报_待学"))
                .andExpect(jsonPath("$.headline").isNotEmpty());
    }

    @Test
    @DisplayName("什么都没学时，给一句提示而不是崩掉")
    void emptyWeekStillWorks() throws Exception {
        String token = login();
        mvc.perform(get("/api/review/weekly").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.newTerms.length()").value(0))
                .andExpect(jsonPath("$.stats.explanations").value(0));
    }
}
