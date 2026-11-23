package com.notesagent.agent.trace;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 追踪与成本（M4.6）。
 *
 * <p>每一次模型调用都必须留下一条 trace：角色、模板版本、模型、延迟、token、
 * 修复次数、工具往返数、装配了哪些分区。缺了它就无法回答"这次判定基于什么"。
 *
 * <p>当前是内存实现；落库（`agent_invocations` 表）在切片 5 接入。
 * 为什么先立内存版：让"每次调用都记录"成为**代码结构上的事实**，
 * 而不是等表建好再补埋点——后者通常就补漏了。
 */
@org.springframework.stereotype.Component
public final class TraceRecorder {

    /** 一条调用轨迹。 */
    public record InvocationTrace(
            long id,
            String role,
            String promptKey,
            int promptVersion,
            String model,
            long latencyMs,
            int tokensIn,
            int tokensOut,
            int repairAttempt,
            int toolRounds,
            List<String> zones,
            boolean failed) {
        public InvocationTrace {
            zones = zones == null ? List.of() : List.copyOf(zones);
        }
    }

    private final List<InvocationTrace> traces = new CopyOnWriteArrayList<>();
    private final AtomicLong seq = new AtomicLong();

    public long nextId() {
        return seq.incrementAndGet();
    }

    public InvocationTrace record(InvocationTrace trace) {
        traces.add(trace);
        return trace;
    }

    public List<InvocationTrace> all() {
        return List.copyOf(traces);
    }

    public long countByRole(String role) {
        return traces.stream().filter(t -> t.role().equals(role)).count();
    }

    public int totalRepairAttempts() {
        return traces.stream().mapToInt(InvocationTrace::repairAttempt).sum();
    }

    public int totalTokens() {
        return traces.stream().mapToInt(t -> t.tokensIn() + t.tokensOut()).sum();
    }
}
