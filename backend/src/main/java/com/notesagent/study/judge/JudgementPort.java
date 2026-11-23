package com.notesagent.study.judge;

import java.util.List;
import java.util.UUID;

/**
 * 判定端口（三段判定的第二段：LLM）。
 *
 * <p>为什么用接口：切片 3a 只做状态机，**不接真实模型**。
 * 生产环境默认注入 {@link BlockedJudge}（永远返回 blocked），
 * 于是"没有判定就无法推进"是**结构性事实**，而不是靠自觉（D6 fail-closed）。
 *
 * <p>切片 3b 会用真实的 LLM Provider 替换它，并补上 rubric 版本、模型标识与原始输出留档。
 */
public interface JudgementPort {

    enum Verdict {
        PASS,
        FAIL,
        BLOCKED
    }

    /** 判定结果。缺失要素用于生成"只纠错不扩写"的反馈（M14）。 */
    record Outcome(Verdict verdict, List<String> missingElements, String detail) {
        public static Outcome pass() {
            return new Outcome(Verdict.PASS, List.of(), null);
        }

        public static Outcome fail(List<String> missing) {
            return new Outcome(Verdict.FAIL, List.copyOf(missing), null);
        }

        public static Outcome blocked(String why) {
            return new Outcome(Verdict.BLOCKED, List.of(), why);
        }
    }

    Outcome judge(UUID ownerId, UUID termId, String restatement);
}
