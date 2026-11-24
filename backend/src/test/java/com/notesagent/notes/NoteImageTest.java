package com.notesagent.notes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 笔记图片：上传、带鉴权读取、租户隔离、类型校验。
 *
 * <p>重点：图片**必须带 Bearer 才能读**，别人的图读不到（RLS 生效）。
 */
@SpringBootTest
@AutoConfigureMockMvc
class NoteImageTest {

    private static final String PASSWORD = "correct-horse-1";
    /** 1x1 透明 PNG。 */
    private static final byte[] PNG = java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==");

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

    private String login() throws Exception {
        String username = "img_" + UUID.randomUUID().toString().substring(0, 8);
        users.insert(UUID.randomUUID(), username, hasher.hash(PASSWORD));
        MvcResult r = mvc.perform(post("/api/auth/login").contentType(APPLICATION_JSON)
                        .content("{\"username\":\"%s\",\"password\":\"%s\"}"
                                .formatted(username, PASSWORD)))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString()).get("token").asText();
    }

    private String upload(String token) throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "a.png", "image/png", PNG);
        MvcResult r = mvc.perform(multipart("/api/notes/images").file(file)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString()).get("id").asText();
    }

    @Test
    @DisplayName("上传后能带鉴权读回，字节一致")
    void uploadAndRead() throws Exception {
        String token = login();
        String id = upload(token);

        MvcResult r = mvc.perform(get("/api/notes/images/" + id)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn();
        assertThat(r.getResponse().getContentAsByteArray()).isEqualTo(PNG);
        assertThat(r.getResponse().getContentType()).contains("image/png");
    }

    @Test
    @DisplayName("不带 token 读图 → 401（token 不进 URL）")
    void readWithoutTokenFails() throws Exception {
        String token = login();
        String id = upload(token);
        mvc.perform(get("/api/notes/images/" + id)).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("别人的图读不到（租户隔离）")
    void otherUserCannotRead() throws Exception {
        String owner = login();
        String id = upload(owner);
        String intruder = login();
        mvc.perform(get("/api/notes/images/" + id)
                        .header("Authorization", "Bearer " + intruder))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("非图片类型被拒绝")
    void rejectsNonImage() throws Exception {
        String token = login();
        MockMultipartFile file = new MockMultipartFile("file", "a.txt", "text/plain",
                "hello".getBytes());
        mvc.perform(multipart("/api/notes/images").file(file)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest());
    }
}
