package com.notesagent.tenant;

import java.util.UUID;
import java.util.function.Function;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 在"已注入租户"的事务里执行业务 SQL。
 *
 * <p>为什么必须用 `set_config('app.uid', ?, true)`：
 * <ul>
 *   <li>`SET LOCAL app.uid = '...'` 不支持参数绑定，只能拼字符串——有注入风险；</li>
 *   <li>`set_config(..., true)` 的第三个参数 true 表示**事务级**，事务结束自动失效，
 *       连接被池复用也不会把上一个租户带给下一个请求（这是 RLS 最经典的踩坑点）。</li>
 * </ul>
 *
 * <p>本类是所有"受 RLS 约束"的查询的唯一入口。以后如果有代码绕过它直接用 JdbcTemplate，
 * 就应当由 Code Review 或架构测试拦下。
 */
@Component
public class TenantAwareJdbc {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    public TenantAwareJdbc(JdbcTemplate jdbc, TransactionTemplate transaction) {
        this.jdbc = jdbc;
        this.transaction = transaction;
    }

    /** 在租户事务里执行一段工作。 */
    public <T> T inTenant(UUID userId, Function<JdbcTemplate, T> work) {
        if (userId == null) {
            throw new IllegalArgumentException("userId 不能为空");
        }
        return transaction.execute(status -> {
            // 用 set_config 而不是 SET LOCAL：前者支持参数绑定（防注入），第三个参数 true = 事务级
            jdbc.queryForObject("select set_config('app.uid', ?, true)", String.class, userId.toString());
            return work.apply(jdbc);
        });
    }

    /** 只读事务，语义同上。 */
    public <T> T readInTenant(UUID userId, Function<JdbcTemplate, T> work) {
        return inTenant(userId, work);
    }
}
