package com.notesagent.terms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 归一化函数的单元测试。
 *
 * <p>这是 Q5 的"可测试、可复现"承诺落实的地方：规则必须写成能断言的纯函数，
 * 而不是"大概相似就合并"。
 */
class TermNameNormalizerTest {

    @Test
    @DisplayName("首尾空白与内部多空格被折叠")
    void collapsesWhitespace() {
        assertThat(TermNameNormalizer.key("  幂等  ")).isEqualTo("幂等");
        assertThat(TermNameNormalizer.key("A   B")).isEqualTo("a b");
    }

    @Test
    @DisplayName("大小写归一（casefold）")
    void casefolds() {
        assertThat(TermNameNormalizer.key("Idempotency")).isEqualTo(TermNameNormalizer.key("idempotency"));
        assertThat(TermNameNormalizer.key("HYPER")).isEqualTo("hyper");
    }

    @Test
    @DisplayName("全角转半角（NFKC）")
    void normalizesWidth() {
        assertThat(TermNameNormalizer.key("ＡＢＣ")).isEqualTo("abc");
    }

    @Test
    @DisplayName("连字符统一")
    void normalizesHyphen() {
        assertThat(TermNameNormalizer.key("read–write")).isEqualTo(TermNameNormalizer.key("read-write"));
        assertThat(TermNameNormalizer.key("a—b")).isEqualTo("a-b");
    }

    @Test
    @DisplayName("只去两端标点，不动中间；括号保留")
    void stripsEdgePunctuationOnly() {
        assertThat(TermNameNormalizer.key("\"幂等\"")).isEqualTo("幂等");
        assertThat(TermNameNormalizer.key("什么-是-幂等")).isEqualTo("什么-是-幂等");
        assertThat(TermNameNormalizer.key("(幂等)")).isEqualTo("(幂等)");
    }

    @Test
    @DisplayName("中英不自动互译：幂等 与 idempotency 是两个不同的 key")
    void doesNotMergeAcrossLanguages() {
        assertThat(TermNameNormalizer.key("幂等")).isNotEqualTo(TermNameNormalizer.key("idempotency"));
    }

    @Test
    @DisplayName("归一化后为空 → 拒绝")
    void rejectsEmpty() {
        assertThatThrownBy(() -> TermNameNormalizer.key("  "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TermNameNormalizer.key(null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
