package com.notesagent.notes;

import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** 未启用 agent 时：不生成草稿（返回不可用），笔记功能退化为手动。 */
@Component
@ConditionalOnProperty(name = "agent.enabled", havingValue = "false", matchIfMissing = true)
public class DisabledNotePort implements NotePort {

    @Override
    public boolean enabled() {
        return false;
    }

    @Override
    public Draft generate(String termName, String explanation, List<String> anchors) {
        throw new IllegalStateException("笔记生成未启用（需要 AGENT_ENABLED=true）");
    }
}
