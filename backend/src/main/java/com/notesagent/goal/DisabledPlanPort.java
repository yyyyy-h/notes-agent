package com.notesagent.goal;

import com.notesagent.api.ApiException;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** 未启用 agent 时的降级：明确报"规划不可用"，而不是编一条路径出来。 */
@Component
@ConditionalOnProperty(name = "agent.enabled", havingValue = "false", matchIfMissing = true)
public class DisabledPlanPort implements PlanPort {

    @Override
    public Plan propose(UUID ownerId, String goal, List<TermRef> existingTerms,
                        List<EdgeRef> existingEdges) {
        throw new ApiException(503, "AGENT_DISABLED",
                "路径规划未启用（需要 AGENT_ENABLED=true 且 agent-service 在运行）");
    }
}
