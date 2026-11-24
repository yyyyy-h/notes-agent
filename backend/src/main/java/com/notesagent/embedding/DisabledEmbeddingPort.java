package com.notesagent.embedding;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** 未启用嵌入时的降级：enabled()=false，调用方跳过向量相关逻辑。 */
@Component
@ConditionalOnProperty(name = "embedding.enabled", havingValue = "false", matchIfMissing = true)
public class DisabledEmbeddingPort implements EmbeddingPort {

    @Override
    public boolean enabled() {
        return false;
    }

    @Override
    public Result embed(String text) {
        throw new IllegalStateException("嵌入未启用（需要 EMBEDDING_ENABLED=true 且 agent-service 在运行）");
    }
}
