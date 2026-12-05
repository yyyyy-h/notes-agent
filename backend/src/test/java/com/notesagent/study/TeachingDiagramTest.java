package com.notesagent.study;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class TeachingDiagramTest {
    @Test
    void recognizesOptionalStepsWithoutReorderingModernLesson() {
        var diagram = TeachingDiagram.fromExplanation("""
                先看计数器被两个线程同时更新的情形。

                ### 机制步骤
                1. 两个线程读到零。
                2. 第一个线程更新成功。

                ### 第二次更新
                第二个线程要重新读取计数器。
                """);
        assertThat(diagram.inline()).isTrue();
        assertThat(diagram.mechanismSteps()).containsExactly(
                new TeachingDiagram.Step("step-1", "两个线程读到零。"),
                new TeachingDiagram.Step("step-2", "第一个线程更新成功。"));
    }

    @Test
    void referenceNumbersAndRemainingExplanationSurviveExtraction() {
        var diagram = TeachingDiagram.fromExplanation("""
                ### 知识地图
                原子计数器 → CAS

                ### 机制图
                1. 两个线程读到零。
                2. 第一个线程更新成功。

                ### 边界
                第二个线程更新前需要重读。
                """);
        assertThat(diagram.knowledgeMap()).isEqualTo("原子计数器 → CAS");
        assertThat(diagram.mechanismSteps()).containsExactly(
                new TeachingDiagram.Step("step-1", "两个线程读到零。"),
                new TeachingDiagram.Step("step-2", "第一个线程更新成功。"));
        assertThat(diagram.commentary()).startsWith("### 边界");
    }

    @Test
    void anUnrecognizedLayoutKeepsTheOriginalMarkdownPresentation() {
        assertThat(TeachingDiagram.fromExplanation("""
                ### 知识地图
                原子计数器 → CAS

                ### 机制图
                1. 两个线程读到零。
                3. 有一个更新失败。
                """)).isNull();
    }
}
