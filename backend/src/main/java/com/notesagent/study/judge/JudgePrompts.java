package com.notesagent.study.judge;

import com.notesagent.agent.prompt.PromptRegistry;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 判定用的提示词（系统约束 + rubric），带**版本号**。
 *
 * <p>版本纪律：改文案必须升版本并新增文件，不允许原地改——
 * 否则历史判定无法复现（D3 / N32）。
 */
@Component
public class JudgePrompts {

    public static final int VERSION = 1;
    public static final int RUBRIC_VERSION = 2;
    public static final String KEY_SYSTEM = "judge-system";
    public static final String KEY_RUBRIC = "judge-rubric";

    private final PromptRegistry registry;

    public JudgePrompts(PromptRegistry registry) {
        this.registry = registry;
        registry.register(new PromptRegistry.PromptTemplate(
                KEY_SYSTEM, VERSION, read("prompts/judge-system-v1.md"), Set.of()));
        registry.register(new PromptRegistry.PromptTemplate(
                KEY_RUBRIC, RUBRIC_VERSION, read("prompts/judge-rubric-v2.md"), Set.of()));
    }

    public PromptRegistry.PromptTemplate system() {
        return registry.get(KEY_SYSTEM, VERSION);
    }

    public PromptRegistry.PromptTemplate rubric() {
        return registry.get(KEY_RUBRIC, RUBRIC_VERSION);
    }

    private static String read(String resource) {
        try (InputStream in = JudgePrompts.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("缺少提示词资源: " + resource);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
