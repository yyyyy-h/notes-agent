package com.notesagent.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.notesagent.api.ApiException;
import com.notesagent.support.PostgresTestContainer;
import com.notesagent.tenant.TenantAwareJdbc;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {
    "ACCOUNT_KEY_ENCRYPTION_KEY=1122334455667788990011223344556677889900112233445566778899001122",
    "TEACHING_SCENE_TOKEN=account-fixture-gateway", "agent.enabled=true"
})
@AutoConfigureMockMvc
class AccountModelKeysTest {
    private static final String PATH = "/api/account/deepseek";
    private static final String FAKE_KEY = "sk-fixture-never-real-key";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PostgresTestContainer.registerProperties(registry);
    }

    @Autowired private MockMvc mvc;
    @Autowired private AuthService auth;
    @Autowired private UserRepository users;
    @Autowired private PasswordHasher hasher;
    @Autowired private TenantAwareJdbc db;
    @Autowired private AccountModelKeys keys;
    @Autowired private ObjectMapper mapper;

    @Test
    void credentialsAreEncryptedOwnerScopedAndNeverReturned() throws Exception {
        UUID owner = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        String first = login(owner);
        String second = login(other);
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/conversations/respond").header("Authorization", second)
                .contentType(APPLICATION_JSON).content("{\"text\":\"可以回复吗\"}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCOUNT_KEY_REQUIRED"));
        var saved = mvc.perform(put(PATH).header("Authorization", first).contentType(APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of("model", "deepseek-v4-pro", "enabled", true, "apiKey", FAKE_KEY))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(true))
                .andReturn().getResponse().getContentAsString();
        assertThat(saved).doesNotContain(FAKE_KEY, "encryptedKey");
        byte[] ciphertext = db.inTenant(owner, sql -> sql.queryForObject(
                "select encrypted_key from app.account_deepseek_keys where owner_id = ?", byte[].class, owner));
        assertThat(new String(ciphertext, StandardCharsets.ISO_8859_1)).doesNotContain(FAKE_KEY);
        mvc.perform(get(PATH).header("Authorization", second)).andExpect(status().isOk())
                .andExpect(jsonPath("$.configured").value(false));
        var headers = new HttpHeaders();
        keys.forward(headers, owner);
        assertThat(headers.getFirst("X-Account-DeepSeek-Key")).isEqualTo(FAKE_KEY);
        assertThat(headers.getFirst("X-Account-DeepSeek-Model")).isEqualTo("deepseek-v4-pro");
        var otherHeaders = new HttpHeaders();
        assertThatThrownBy(() -> keys.forward(otherHeaders, other)).isInstanceOfSatisfying(ApiException.class,
                err -> assertThat(err.code()).isEqualTo("ACCOUNT_KEY_REQUIRED"));
        assertThat(otherHeaders).isEmpty();
        mvc.perform(put(PATH).header("Authorization", first).contentType(APPLICATION_JSON)
                .content("{\"model\":\"deepseek-flash\",\"enabled\":false}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.configured").value(true));
        var disabled = new HttpHeaders();
        assertThatThrownBy(() -> keys.forward(disabled, owner)).isInstanceOfSatisfying(ApiException.class,
                err -> assertThat(err.code()).isEqualTo("ACCOUNT_KEY_REQUIRED"));
        assertThat(disabled).isEmpty();
        mvc.perform(delete(PATH).header("Authorization", first)).andExpect(status().isOk())
                .andExpect(jsonPath("$.configured").value(false));
    }

    private String login(UUID owner) {
        String username = "acct-" + owner.toString().substring(0, 8);
        String password = "account-fixture-password";
        users.insert(owner, username, hasher.hash(password));
        return "Bearer " + auth.login(username, password, "test").token();
    }
}
