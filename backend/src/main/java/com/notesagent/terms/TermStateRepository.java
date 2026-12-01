package com.notesagent.terms;

import com.notesagent.tenant.TenantAwareJdbc;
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

    public boolean enqueue(UUID ownerId, UUID termId) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update("""
                update app.terms set status = 'queued', status_changed_at = now(), updated_at = now(),
                    version = version + 1
                where id = ? and owner_id = ? and status = 'unknown'
                """, termId, ownerId)) == 1;
    }
}
