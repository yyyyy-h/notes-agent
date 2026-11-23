package com.notesagent.tenant;

import java.util.Optional;
import java.util.UUID;

/**
 * 当前请求的租户（用户）上下文。
 *
 * <p>设计约束（D2 / D5）：
 * <ul>
 *   <li>它只在**一次请求的线程内**有意义，请求结束必须清除，避免串号；</li>
 *   <li>业务 SQL 一律通过 {@link TenantAwareJdbc} 执行，由它在事务内 `set_config('app.uid', ..., true)`，
 *       这样 RLS 才能生效；</li>
 *   <li>本类不读时钟、不碰数据库，纯粹承载身份。</li>
 * </ul>
 */
public final class TenantContext {

    private static final ThreadLocal<UUID> CURRENT = new ThreadLocal<>();

    private TenantContext() {
    }

    public static void set(UUID userId) {
        CURRENT.set(userId);
    }

    public static Optional<UUID> current() {
        return Optional.ofNullable(CURRENT.get());
    }

    /** 取当前用户；缺失即视为未认证，抛异常由上层映射成 401。 */
    public static UUID require() {
        UUID id = CURRENT.get();
        if (id == null) {
            throw new IllegalStateException("缺少租户上下文：该请求未经认证");
        }
        return id;
    }

    public static void clear() {
        CURRENT.remove();
    }
}
