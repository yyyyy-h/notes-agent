package com.notesagent.study.judge;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 判定端口的**默认**实现：永远返回 blocked。
 *
 * <p>这不是占位代码，而是 D6（fail-closed）的直接体现：
 * 未启用真实模型时，任何术语都到不了 `confirmed`——"没有判定就不能推进"是结构事实。
 *
 * <p>当 `llm.enabled=true` 时本 Bean 不注册，由 {@link LlmJudge} 接管。
 * 但它仍保留：将来模型临时不可用时，降级路径就是它。
 */
@Component
@ConditionalOnProperty(name = "llm.enabled", havingValue = "false", matchIfMissing = true)
public class BlockedJudge implements JudgementPort {

    private static final Logger log = LoggerFactory.getLogger(BlockedJudge.class);

    @Override
    public Outcome judge(UUID ownerId, UUID termId, String restatement) {
        log.warn("未启用真实判定服务（llm.enabled=false），按 fail-closed 返回 blocked（term={}）", termId);
        return Outcome.blocked("判定服务尚未启用：按 fail-closed 策略阻塞，不允许推进");
    }
}
