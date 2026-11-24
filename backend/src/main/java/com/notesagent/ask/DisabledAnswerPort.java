package com.notesagent.ask;

import com.notesagent.api.ApiException;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** 未启用 agent 时：明确告知不可答疑，不假装懂。 */
@Component
@ConditionalOnProperty(name = "agent.enabled", havingValue = "false", matchIfMissing = true)
public class DisabledAnswerPort implements AnswerPort {

    @Override
    public Answer ask(UUID ownerId, String termName, String question, int remainingBudget,
                      String mode) {
        throw new ApiException(503, "AGENT_DISABLED",
                "答疑未启用（需要 AGENT_ENABLED=true 且 agent-service 在运行）");
    }
}
