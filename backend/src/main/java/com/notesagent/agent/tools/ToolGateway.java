package com.notesagent.agent.tools;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工具网关（M4.8）。
 *
 * <p>它是"模型可以要资料，但不能决定循环边界"这条设计的执行者（1D §3.4）：
 * <ul>
 *   <li>只有注册表里的工具可被调用，且**必须声明只读**；</li>
 *   <li>往返次数由代码限定（默认 2 次），模型无权决定"再查一次"；</li>
 *   <li>每次调用都被记录，供审计回看。</li>
 * </ul>
 *
 * <p>本类不真正执行外部 IO——执行器由具体工具实现注入，便于测试。
 */
public final class ToolGateway {

    /** 工具声明。readOnly 必须为 true，否则不允许注册到这个网关。 */
    public record ToolSpec(String name, String description, boolean readOnly) {
        public ToolSpec {
            if (name == null || name.isBlank()) {
                throw new IllegalArgumentException("工具名不能为空");
            }
        }
    }

    /** 一次调用请求（round 从 1 开始）。 */
    public record ToolInvocation(String toolName, String argumentsJson, int round) {
    }

    /** 调用结果。结果内容一律被视为不可信数据（装配时进 Z3）。 */
    public record ToolResult(String toolName, String content, String source, int round) {
    }

    /** 拒绝原因码，与验收剧本的断言一一对应。 */
    public enum RejectReason {
        UNKNOWN_TOOL,
        TOOL_NOT_READONLY,
        ROUND_LIMIT_EXCEEDED
    }

    /** 调用被拒绝。 */
    public static final class ToolRejectedException extends RuntimeException {
        private final RejectReason reason;

        public ToolRejectedException(RejectReason reason, String detail) {
            super(reason + ": " + detail);
            this.reason = reason;
        }

        public RejectReason reason() {
            return reason;
        }
    }

    /** 工具执行函数。 */
    @FunctionalInterface
    public interface ToolExecutor {
        String execute(String argumentsJson);
    }

    private final Map<String, ToolSpec> specs = new LinkedHashMap<>();
    private final Map<String, ToolExecutor> executors = new LinkedHashMap<>();
    private final int maxRounds;
    private final List<ToolResult> calls = new ArrayList<>();

    public ToolGateway(int maxRounds) {
        if (maxRounds < 1) {
            throw new IllegalArgumentException("往返上限必须 >= 1");
        }
        this.maxRounds = maxRounds;
    }

    public void register(ToolSpec spec, ToolExecutor executor) {
        if (!spec.readOnly()) {
            // 结构上就不允许非只读工具进入网关——不给"以后可能放开"留口子
            throw new IllegalArgumentException("工具必须只读: " + spec.name());
        }
        specs.put(spec.name(), spec);
        executors.put(spec.name(), executor);
    }

    public List<ToolSpec> registeredTools() {
        return List.copyOf(specs.values());
    }

    public int maxRounds() {
        return maxRounds;
    }

    /** 调用。任一条不满足即抛 {@link ToolRejectedException}，不产生副作用。 */
    public ToolResult invoke(ToolInvocation invocation) {
        ToolSpec spec = specs.get(invocation.toolName());
        if (spec == null) {
            throw new ToolRejectedException(RejectReason.UNKNOWN_TOOL, invocation.toolName());
        }
        if (!spec.readOnly()) {
            throw new ToolRejectedException(RejectReason.TOOL_NOT_READONLY, invocation.toolName());
        }
        if (invocation.round() > maxRounds) {
            throw new ToolRejectedException(
                    RejectReason.ROUND_LIMIT_EXCEEDED,
                    "round=" + invocation.round() + " > max=" + maxRounds);
        }

        String content = executors.get(invocation.toolName()).execute(invocation.argumentsJson());
        ToolResult result = new ToolResult(
                invocation.toolName(), content, "local", invocation.round());
        calls.add(result);
        return result;
    }

    /** 全部调用记录（审计用）。 */
    public List<ToolResult> callLog() {
        return List.copyOf(calls);
    }

    public int toolRounds() {
        return calls.size();
    }
}
