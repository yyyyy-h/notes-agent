package com.notesagent.agent.llm;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * LLM 配置。
 *
 * <p>密钥只从环境变量读（`LLM_API_KEY`），**不写进任何配置文件**。
 * 未配置密钥时 `enabled` 应为 false，系统自动退回 fail-closed 的阻塞判定。
 */
@ConfigurationProperties(prefix = "llm")
public class LlmProperties {

    /** 是否启用真实模型判定。false → 使用 BlockedJudge（fail-closed）。 */
    private boolean enabled = false;

    private String baseUrl = "https://api.deepseek.com";

    /** 模型名。判定用便宜够用的即可。 */
    private String model = "deepseek-flash";

    private String apiKey = "";

    /** 单次调用超时（秒）。 */
    private int timeoutSeconds = 60;

    /** 修复循环上限（输出不合契约时的重试次数）。 */
    private int repairAttempts = 2;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getModel() {
        return model;
    }

    public void setModel(String model) {
        this.model = model;
    }

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    public int getTimeoutSeconds() {
        return timeoutSeconds;
    }

    public void setTimeoutSeconds(int timeoutSeconds) {
        this.timeoutSeconds = timeoutSeconds;
    }

    public int getRepairAttempts() {
        return repairAttempts;
    }

    public void setRepairAttempts(int repairAttempts) {
        this.repairAttempts = repairAttempts;
    }
}
