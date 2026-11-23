package com.notesagent.study.judge;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 判定端口的默认实现：**永远返回 blocked**。
 *
 * <p>这不是占位代码，而是 D6（fail-closed）的直接体现：
 * 在真实判定服务接入之前，系统**必须**卡在"判定阻塞"，而不是放行。
 *
 * <p>切片 3b 接入真实模型后，这个 Bean 会被替换掉；届时它仍然保留，
 * 用于"模型不可用"时的降级路径。
 */
@Component
public class BlockedJudge implements JudgementPort {

    private static final Logger log = LoggerFactory.getLogger(BlockedJudge.class);

    @Override
    public Outcome judge(UUID ownerId, UUID termId, String restatement) {
        log.warn("判定服务未接入，按 fail-closed 返回 blocked（term={}）", termId);
        return Outcome.blocked("判定服务尚未接入：按 fail-closed 策略阻塞，不允许推进");
    }
}
