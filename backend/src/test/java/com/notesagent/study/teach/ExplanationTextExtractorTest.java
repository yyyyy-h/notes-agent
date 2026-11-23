package com.notesagent.study.teach;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 从流式 JSON 里渐进提取 explanation 的单元测试。
 *
 * <p>重点：**分段到达**时也要能正确解码（转义、Unicode 转义、被打断的转义序列）。
 */
class ExplanationTextExtractorTest {

    @Test
    @DisplayName("一次给完整的 JSON，能取出 explanation")
    void fullJson() {
        ExplanationTextExtractor ex = new ExplanationTextExtractor();
        ex.accept("{\"explanation\":\"幂等就是重复执行结果一致。\",\"new_terms\":[]}");
        assertThat(ex.visible()).isEqualTo("幂等就是重复执行结果一致。");
    }

    @Test
    @DisplayName("分段到达：每次只多出一点，最终文本正确")
    void chunked() {
        ExplanationTextExtractor ex = new ExplanationTextExtractor();
        assertThat(ex.accept("{\"expla")).isNull();
        ex.accept("nation\":\"幂等");
        ex.accept("就是重复执行");
        ex.accept("结果一致。\",\"new_terms\":[]}");
        assertThat(ex.visible()).isEqualTo("幂等就是重复执行结果一致。");
    }

    @Test
    @DisplayName("转义字符被正确还原（引号、换行、反斜杠）")
    void escapes() {
        ExplanationTextExtractor ex = new ExplanationTextExtractor();
        ex.accept("{\"explanation\":\"他说\\\"幂等\\\"\\n换行\\\\反斜杠\",\"new_terms\":[]}");
        assertThat(ex.visible()).isEqualTo("他说\"幂等\"\n换行\\反斜杠");
    }

    @Test
    @DisplayName("Unicode 转义被还原，且被截断时不会输出乱码")
    void unicodeEscape() {
        ExplanationTextExtractor ex = new ExplanationTextExtractor();
        ex.accept("{\"explanation\":\"\\u5e42\\u7b49");
        assertThat(ex.visible()).isEqualTo("幂等");

        ExplanationTextExtractor partial = new ExplanationTextExtractor();
        partial.accept("{\"explanation\":\"\\u5e4");
        assertThat(partial.visible()).isEmpty();
        partial.accept("2\\u7b49\"}");
        assertThat(partial.visible()).isEqualTo("幂等");
    }

    @Test
    @DisplayName("字段顺序不对（explanation 不在前面）时返回 null，上层退化为不流式")
    void missingKey() {
        ExplanationTextExtractor ex = new ExplanationTextExtractor();
        ex.accept("{\"new_terms\":[{\"name\":\"进程\"}]");
        assertThat(ex.visible()).isNull();
    }

    @Test
    @DisplayName("原始缓冲完整保留，供最终 JSON 解析")
    void rawIsPreserved() {
        ExplanationTextExtractor ex = new ExplanationTextExtractor();
        ex.accept("{\"explanation\":\"abc");
        ex.accept("\",\"new_terms\":[]}");
        assertThat(ex.raw()).isEqualTo("{\"explanation\":\"abc\",\"new_terms\":[]}");
    }
}
