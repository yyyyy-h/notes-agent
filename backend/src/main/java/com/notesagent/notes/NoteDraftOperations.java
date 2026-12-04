package com.notesagent.notes;

import com.notesagent.api.ApiException;
import com.notesagent.tenant.TenantAwareJdbc;
import java.util.UUID;
import java.util.Objects;
import org.springframework.stereotype.Repository;

/** 保存用户发起的草稿请求。领取和提交各用一个短事务。 */
@Repository
public class NoteDraftOperations {

    record Claim(UUID leaseId, UUID noteId) {}
    private record Operation(UUID termId, UUID conversationId, UUID noteId, boolean running) {}

    private final TenantAwareJdbc tenantJdbc;

    public NoteDraftOperations(TenantAwareJdbc tenantJdbc) {
        this.tenantJdbc = tenantJdbc;
    }

    Claim claim(UUID ownerId, UUID operationId, UUID termId, UUID conversationId) {
        return tenantJdbc.inTenant(ownerId, jdbc -> {
            jdbc.update("""
                    insert into app.note_draft_operations (owner_id, operation_id, term_id, conversation_id)
                    values (?, ?, ?, ?) on conflict (owner_id, operation_id) do nothing
                    """, ownerId, operationId, termId, conversationId);
            Operation operation = jdbc.queryForObject("""
                    select term_id, conversation_id, note_id, coalesce(lease_until > clock_timestamp(), false) as running
                    from app.note_draft_operations where owner_id = ? and operation_id = ? for update
                    """, (rs, row) -> new Operation(rs.getObject("term_id", UUID.class),
                            rs.getObject("conversation_id", UUID.class), rs.getObject("note_id", UUID.class),
                            rs.getBoolean("running")),
                    ownerId, operationId);
            if (!Objects.equals(termId, operation.termId()) || !Objects.equals(conversationId, operation.conversationId())) {
                throw new ApiException(409, "NOTE_OPERATION_CONFLICT", "该操作已绑定到其他笔记来源");
            }
            if (operation.noteId() != null) {
                return new Claim(null, operation.noteId());
            }
            if (operation.running()) {
                throw new ApiException(409, "NOTE_OPERATION_RUNNING", "笔记草稿仍在生成");
            }
            UUID leaseId = UUID.randomUUID();
            jdbc.update("""
                    update app.note_draft_operations
                    set lease_id = ?, lease_until = clock_timestamp() + interval '5 minutes'
                    where owner_id = ? and operation_id = ?
                    """, leaseId, ownerId, operationId);
            return new Claim(leaseId, null);
        });
    }

    void complete(UUID ownerId, UUID operationId, UUID leaseId, UUID noteId, Runnable insertDraft) {
        tenantJdbc.inTenant(ownerId, jdbc -> {
            int updated = jdbc.update("""
                    update app.note_draft_operations set note_id = ?, lease_id = null, lease_until = null
                    where owner_id = ? and operation_id = ? and lease_id = ?
                    """, noteId, ownerId, operationId, leaseId);
            if (updated != 1) {
                throw new ApiException(409, "NOTE_OPERATION_RUNNING", "请重试以获取笔记草稿");
            }
            insertDraft.run();
            return null;
        });
    }

    void release(UUID ownerId, UUID operationId, UUID leaseId) {
        tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update("""
                update app.note_draft_operations set lease_id = null, lease_until = null
                where owner_id = ? and operation_id = ? and lease_id = ?
                """, ownerId, operationId, leaseId));
    }
}
