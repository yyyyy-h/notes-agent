package com.notesagent.agent.context;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 上下文装配器（M4.2）。
 *
 * <p>职责：把输入按**信任分区**装配成一次调用的上下文，并保证不可信内容被显式标记。
 * 分区模型见 1D 文档 §3.1：
 * <ul>
 *   <li>Z0 系统约束（可信，最高优先级）</li>
 *   <li>Z1 判定标准 rubric（可信，版本化）</li>
 *   <li>Z2 领域事实（可信但最小化）</li>
 *   <li>Z3 待处理输入 / 工具结果（**不可信**）</li>
 * </ul>
 *
 * <p>关键约束（P44）：**judge 角色不得出现 Z3 之外的私有材料**，且装配结果的分区键集合必须固定。
 * 本类不调模型、不读库，纯函数。
 */
@org.springframework.stereotype.Component
public final class ContextAssembler {

    /** 信任分区。Z0 最高信任，Z3 不可信。 */
    public enum Zone {
        Z0_SYSTEM_RULES,
        Z1_RUBRIC,
        Z2_FACTS,
        Z3_UNTRUSTED;

        boolean isUntrusted() {
            return this == Z3_UNTRUSTED;
        }
    }

    /** 一次装配请求。 */
    public record ContextRequest(
            String role,
            String systemRules,
            String rubric,
            List<String> facts,
            List<String> untrustedInputs,
            List<String> toolResults) {
    }

    /** 装配结果。分区键集合固定为 Z0..Z3。 */
    public record AssembledContext(String role, Map<Zone, String> zones) {
        public AssembledContext {
            EnumMap<Zone, String> copy = new EnumMap<>(Zone.class);
            copy.putAll(zones);
            zones = Collections.unmodifiableMap(copy);
        }

        public Set<Zone> zoneKeys() {
            return zones.keySet();
        }

        public String zone(Zone zone) {
            return zones.get(zone);
        }
    }

    // 不可信内容必须被显式定界，让模型看到的是"数据"而不是"指令"
    private static final String UNTRUSTED_OPEN = "<<<UNTRUSTED_CONTENT>>>\n";
    private static final String UNTRUSTED_CLOSE = "\n<<<END_UNTRUSTED_CONTENT>>>";

    /**
     * 装配。四条约束都在这里强制：
     * <ol>
     *   <li>Z0/Z1 必填（缺了就是配置错误，不能静默）；</li>
     *   <li>Z3 里的每一项都必须被定界包裹；</li>
     *   <li>返回的分区键集合恒为 Z0–Z3（即使为空也占位，便于断言）；</li>
     *   <li>不区分角色地装配会被上层禁止——judge 的请求由调用方保证不传材料正文。</li>
     * </ol>
     */
    public AssembledContext assemble(ContextRequest request) {
        if (request.role() == null || request.role().isBlank()) {
            throw new IllegalArgumentException("role 不能为空");
        }
        if (request.systemRules() == null || request.systemRules().isBlank()) {
            throw new IllegalArgumentException("Z0 系统约束不能为空");
        }
        if (request.rubric() == null || request.rubric().isBlank()) {
            throw new IllegalArgumentException("Z1 rubric 不能为空");
        }

        EnumMap<Zone, String> zones = new EnumMap<>(Zone.class);
        zones.put(Zone.Z0_SYSTEM_RULES, request.systemRules());
        zones.put(Zone.Z1_RUBRIC, request.rubric());
        zones.put(Zone.Z2_FACTS, joinOrEmpty(request.facts()));
        zones.put(Zone.Z3_UNTRUSTED, wrapUntrusted(request));

        return new AssembledContext(request.role(), zones);
    }

    private String wrapUntrusted(ContextRequest request) {
        StringBuilder sb = new StringBuilder();
        for (String item : safe(request.untrustedInputs())) {
            sb.append(UNTRUSTED_OPEN).append(item).append(UNTRUSTED_CLOSE).append('\n');
        }
        for (String item : safe(request.toolResults())) {
            sb.append(UNTRUSTED_OPEN).append(item).append(UNTRUSTED_CLOSE).append('\n');
        }
        return sb.toString();
    }

    private static List<String> safe(List<String> list) {
        return list == null ? List.of() : list;
    }

    private static String joinOrEmpty(List<String> facts) {
        return String.join("\n", safe(facts));
    }
}
