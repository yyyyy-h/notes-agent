package com.notesagent.audit;

import java.util.List;
import java.util.UUID;

/**
 * 术语审计端口：讲解落库后，找出"被引入但没声明"的概念词。
 *
 * <p>**只提示，不阻断**——阻断会让讲解频繁失败。
 */
public interface AuditPort {

    record Suspected(String name, String why) {
    }

    boolean enabled();

    List<Suspected> audit(UUID ownerId, String termName, List<String> knownTerms,
                          List<String> declaredTerms, String explanation);
}
