package com.notesagent.audit;

import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** 未启用 agent 时：不做审计（返回空），讲解流程不受影响。 */
@Component
@ConditionalOnProperty(name = "agent.enabled", havingValue = "false", matchIfMissing = true)
public class DisabledAuditPort implements AuditPort {

    @Override
    public boolean enabled() {
        return false;
    }

    @Override
    public List<Suspected> audit(UUID ownerId, String termName, List<String> knownTerms,
                                 List<String> declaredTerms, String explanation) {
        return List.of();
    }
}
