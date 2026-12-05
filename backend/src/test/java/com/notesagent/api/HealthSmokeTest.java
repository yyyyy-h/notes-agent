package com.notesagent.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.notesagent.support.PostgresTestContainer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 骨架冒烟测试：应用上下文（含数据源与 Flyway）能起来，契约端点可访问。
 *
 * <p>引入 PostgreSQL 后，上下文启动会执行 Flyway 迁移——这本身就验证了
 * 「迁移能在应用生命周期内跑通」。
 */
@SpringBootTest
@AutoConfigureMockMvc
class HealthSmokeTest {

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        PostgresTestContainer.registerProperties(registry);
    }

    @Autowired
    private MockMvc mockMvc;

    @Test
    @DisplayName("应用上下文能加载，/api/health 返回 UP")
    void apiHealthShouldReturnUp() throws Exception {
        mockMvc.perform(get("/api/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.service").value("notes-agent"))
                .andExpect(jsonPath("$.apiVersion").value("v1"));
    }

    @Test
    @DisplayName("Actuator health 端点可用且为 UP（含数据库连通性）")
    void actuatorHealthShouldBeUp() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    @DisplayName("未暴露的 Actuator 端点必须不可访问（最小暴露面）")
    void unexposedActuatorEndpointShouldBeUnavailable() throws Exception {
        mockMvc.perform(get("/actuator/env")).andExpect(status().isNotFound());
    }

    @Test
    void servesClientRoutesWithoutCatchingMissingApiOrStaticResources() throws Exception {
        for (String path : java.util.List.of("/chat", "/chat/5d03c871-2265-490a-9e0e-d2c40740803c",
                "/notes", "/notes/57472d04-2d4a-4b4d-96d2-c36974f9233d/", "/graph", "/review", "/terms")) {
            mockMvc.perform(get(path)).andExpect(status().isOk()).andExpect(forwardedUrl("/index.html"));
        }
        mockMvc.perform(get("/api/not-a-real-endpoint")).andExpect(status().isNotFound());
        mockMvc.perform(get("/assets/missing.js")).andExpect(status().isNotFound());
        mockMvc.perform(get("/notes/missing.js")).andExpect(status().isNotFound());
    }
}
