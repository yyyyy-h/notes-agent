package com.notesagent.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 骨架冒烟测试：证明应用上下文能起来、契约端点可访问。
 *
 * <p>这不是"业务测试"，只证明本切片的目标：**空壳可运行**。
 */
@SpringBootTest
@AutoConfigureMockMvc
class HealthSmokeTest {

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
    @DisplayName("Actuator health 端点可用且为 UP")
    void actuatorHealthShouldBeUp() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    @DisplayName("未暴露的 Actuator 端点必须不可访问（最小暴露面）")
    void unexposedActuatorEndpointShouldBeUnavailable() throws Exception {
        // env 端点默认存在但未纳入 exposure，访问应为 404
        mockMvc.perform(get("/actuator/env")).andExpect(status().isNotFound());
    }
}
