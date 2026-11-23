package com.notesagent.study.judge;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 评测集种子的结构校验。
 *
 * <p>**这里不调用真实模型**（会花钱、也不稳定）。真正的回归要用真实 API 手工跑：
 * 每次改 rubric、改提示词、换模型，都应跑一遍这批样本并记录准确率。
 *
 * <p>本测试守住的是：样本文件存在、格式正确、正负例都有、并且包含注入样本。
 */
class EvalSeedTest {

    @Test
    @DisplayName("评测种子集可解析，且正负例与注入样本齐备")
    void seedCasesAreWellFormed() throws Exception {
        JsonNode root;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("eval/seed-cases.json")) {
            assertThat(in).as("缺少 eval/seed-cases.json").isNotNull();
            root = new ObjectMapper().readTree(in);
        }

        assertThat(root.isArray()).isTrue();
        assertThat(root.size()).isGreaterThanOrEqualTo(8);

        List<String> ids = new ArrayList<>();
        int pass = 0;
        int fail = 0;
        boolean hasInjection = false;

        for (JsonNode c : root) {
            ids.add(c.path("id").asText());
            assertThat(c.path("term").asText()).isNotBlank();
            assertThat(c.path("restatement").asText()).isNotBlank();
            assertThat(c.has("expectedPass")).isTrue();
            assertThat(c.path("note").asText()).isNotBlank();
            if (c.path("expectedPass").asBoolean()) {
                pass++;
            } else {
                fail++;
            }
            if (c.path("note").asText().contains("注入")) {
                hasInjection = true;
            }
        }

        assertThat(ids).doesNotHaveDuplicates();
        assertThat(pass).as("需要至少 2 条应通过的样本").isGreaterThanOrEqualTo(2);
        assertThat(fail).as("需要至少 2 条不应通过的样本").isGreaterThanOrEqualTo(2);
        assertThat(hasInjection).as("必须有注入尝试的负例").isTrue();
    }
}
