package com.notesagent.agent.eval;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * 评测与回归（M4.5）。
 *
 * <p>目的：让"判定质量"从形容词变成数字（1D §3.3）。
 * 每次改 rubric、改模板、换模型都跑一遍，输出准确率与误判清单。
 *
 * <p>当前只提供运行框架与指标计算；标注样本库在后续切片接入。
 * 空样本集视为"未运行"，返回 0 / 0，**不伪装成 100%**。
 */
public final class EvalRunner {

    /** 一条标注样本。 */
    public record EvalCase(String id, String input, boolean expectedPass, String note) {
    }

    /** 单条结果。 */
    public record EvalResult(String caseId, boolean expectedPass, boolean actualPass) {
        public boolean correct() {
            return expectedPass == actualPass;
        }
    }

    /** 一次回归汇总。 */
    public record EvalReport(int total, int correct, List<EvalResult> results) {
        public double accuracy() {
            // 空集返回 0 而不是 1.0：没有样本就没有证据
            return total == 0 ? 0.0 : (double) correct / total;
        }

        public List<EvalResult> misjudged() {
            return results.stream().filter(r -> !r.correct()).toList();
        }
    }

    /**
     * 跑一遍回归。
     *
     * @param cases    标注样本
     * @param judge    待测判定函数：输入 → 是否通过
     */
    public EvalReport run(List<EvalCase> cases, Function<String, Boolean> judge) {
        List<EvalCase> safeCases = cases == null ? List.of() : cases;
        List<EvalResult> results = new ArrayList<>(safeCases.size());
        int correct = 0;
        for (EvalCase c : safeCases) {
            boolean actual = Boolean.TRUE.equals(judge.apply(c.input()));
            EvalResult r = new EvalResult(c.id(), c.expectedPass(), actual);
            results.add(r);
            if (r.correct()) {
                correct++;
            }
        }
        return new EvalReport(safeCases.size(), correct, List.copyOf(results));
    }
}
