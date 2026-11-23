package com.notesagent.agent.prompt;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 提示词注册表（M4.1）。
 *
 * <p>核心规则：**模板不可变、必须按版本引用**（决策 M32/N32）。
 * 改动模板 = 注册一个新版本，绝不覆盖旧版本——否则历史判定无法复现。
 *
 * <p>本类刻意不依赖 Spring、不依赖数据库：版本表落库由后续切片接入，
 * 当前用内存实现先立住"不可变 + 必须指定版本"这两条语义。
 */
@org.springframework.stereotype.Component
public final class PromptRegistry {

    /** 一条提示词模板。 */
    public record PromptTemplate(String key, int version, String body, Set<String> variables) {
        public PromptTemplate {
            if (key == null || key.isBlank()) {
                throw new IllegalArgumentException("prompt key 不能为空");
            }
            if (version < 1) {
                throw new IllegalArgumentException("prompt version 必须 >= 1");
            }
            if (body == null || body.isBlank()) {
                throw new IllegalArgumentException("prompt body 不能为空");
            }
            variables = variables == null ? Set.of() : Set.copyOf(variables);
        }
    }

    /** 引用了不存在的模板/版本时抛出。 */
    public static final class PromptNotFoundException extends RuntimeException {
        public PromptNotFoundException(String key, int version) {
            super("提示词不存在: " + key + " v" + version);
        }
    }

    private final Map<String, Map<Integer, PromptTemplate>> templates = new LinkedHashMap<>();

    /** 注册一个版本。同一 (key, version) 重复注册且内容不同 → 拒绝（不可变）。 */
    public synchronized void register(PromptTemplate template) {
        Map<Integer, PromptTemplate> versions =
                templates.computeIfAbsent(template.key(), k -> new LinkedHashMap<>());
        PromptTemplate existing = versions.get(template.version());
        if (existing != null && !existing.equals(template)) {
            throw new IllegalStateException(
                    "提示词版本不可覆盖: " + template.key() + " v" + template.version()
                            + "（改模板请新增版本）");
        }
        versions.put(template.version(), template);
    }

    /** 必须指定版本号取模板——没有"取最新版"这个 API，防止调用方漂移。 */
    public PromptTemplate get(String key, int version) {
        return Optional.ofNullable(templates.get(key))
                .map(m -> m.get(version))
                .orElseThrow(() -> new PromptNotFoundException(key, version));
    }

    public List<PromptTemplate> versions(String key) {
        return Optional.ofNullable(templates.get(key))
                .map(m -> List.copyOf(m.values()))
                .orElse(List.of());
    }

    public int latestVersion(String key) {
        return versions(key).stream().mapToInt(PromptTemplate::version).max().orElse(0);
    }
}
