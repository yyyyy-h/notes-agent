package com.notesagent.terms;

import com.notesagent.tenant.TenantAwareJdbc;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;

/**
 * 术语状态迁移（带"当前状态"守卫，防并发/错序推进）。
 *
 * <p>放在 terms 包而不是 study 包：状态是术语自身的属性，
 * 这样依赖方向是 study → terms 单向，不会形成包级循环。
 */
@Repository
public class TermStateRepository {

    private final TenantAwareJdbc tenantJdbc;

    public TermStateRepository(TenantAwareJdbc tenantJdbc) {
        this.tenantJdbc = tenantJdbc;
    }

    public Optional<String> status(UUID ownerId, UUID termId) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                        "select status from app.terms where id = ? and owner_id = ?",
                        (rs, n) -> rs.getString("status"), termId, ownerId)
                .stream().findFirst());
    }

    /**
     * 仅当当前状态等于 {@code from} 时才迁移。
     *
     * @return 是否成功（false 表示状态已变，调用方应据实返回冲突）
     */
    public boolean transition(UUID ownerId, UUID termId, String from, String to) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update(
                "update app.terms set status = ?, status_changed_at = now(), updated_at = now(), "
                        + "version = version + 1, "
                        + "explained_at = case when ? = 'explained' then now() else explained_at end, "
                        + "confirmed_at = case when ? = 'confirmed' then now() else confirmed_at end "
                        + "where id = ? and owner_id = ? and status = ?",
                to, to, to, termId, ownerId, from)) == 1;
    }

    /** 记录掌握依据：judgement（判定通过后确认） / self（用户自认）。 */
    public void setConfirmedBy(UUID ownerId, UUID termId, String by) {
        tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update(
                "update app.terms set confirmed_by = ? where id = ? and owner_id = ?",
                by, termId, ownerId));
    }

    /** 挂起：必须带理由（M13）。 */
    public boolean park(UUID ownerId, UUID termId, String reason) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update(
                "update app.terms set status = 'parked', parked_reason = ?, status_changed_at = now(), "
                        + "updated_at = now(), version = version + 1 "
                        + "where id = ? and owner_id = ? and status <> 'confirmed'",
                reason, termId, ownerId)) == 1;
    }

    /** 把该术语从待解释队列里移出（解释完成时调用）。 */
    public void dequeueIfQueued(UUID ownerId, UUID termId) {
        tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update(
                "update app.term_queue set popped_at = now() "
                        + "where owner_id = ? and term_id = ? and popped_at is null",
                ownerId, termId));
    }
}
