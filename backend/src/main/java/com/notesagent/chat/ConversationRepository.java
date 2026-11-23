package com.notesagent.chat;

import com.notesagent.tenant.TenantAwareJdbc;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;

/** 会话与消息的读写（全部走 TenantAwareJdbc，RLS 生效）。 */
@Repository
public class ConversationRepository {

    public record Conversation(UUID id, String title, String updatedAt, int messageCount) {
    }

    public record Message(UUID id, String role, String content, String meta, String createdAt) {
    }

    private final TenantAwareJdbc tenantJdbc;

    public ConversationRepository(TenantAwareJdbc tenantJdbc) {
        this.tenantJdbc = tenantJdbc;
    }

    public void insert(UUID ownerId, UUID id, String title) {
        tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update(
                "insert into app.conversations (id, owner_id, title) values (?, ?, ?)",
                id, ownerId, title));
    }

    public List<Conversation> list(UUID ownerId, int limit) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                "select c.id, c.title, c.updated_at, "
                        + " (select count(*) from app.conversation_messages m where m.conversation_id = c.id) as n "
                        + "from app.conversations c where c.owner_id = ? "
                        + "order by c.updated_at desc limit ?",
                (rs, i) -> new Conversation(
                        rs.getObject("id", UUID.class),
                        rs.getString("title"),
                        rs.getTimestamp("updated_at").toInstant().toString(),
                        rs.getInt("n")),
                ownerId, limit));
    }

    public Optional<String> title(UUID ownerId, UUID id) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                        "select title from app.conversations where id = ? and owner_id = ?",
                        (rs, i) -> rs.getString("title"), id, ownerId)
                .stream().findFirst());
    }

    public void rename(UUID ownerId, UUID id, String title) {
        tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update(
                "update app.conversations set title = ?, updated_at = now() "
                        + "where id = ? and owner_id = ?",
                title, id, ownerId));
    }

    public boolean delete(UUID ownerId, UUID id) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update(
                "delete from app.conversations where id = ? and owner_id = ?", id, ownerId)) == 1;
    }

    public void appendMessage(UUID ownerId, UUID conversationId, UUID id, String role,
                              String content, String metaJson) {
        tenantJdbc.inTenant(ownerId, jdbc -> {
            jdbc.update(
                    "insert into app.conversation_messages "
                            + "(id, conversation_id, owner_id, role, content, meta) "
                            + "values (?, ?, ?, ?, ?, cast(? as jsonb))",
                    id, conversationId, ownerId, role, content, metaJson);
            jdbc.update("update app.conversations set updated_at = now() "
                    + "where id = ? and owner_id = ?", conversationId, ownerId);
            return null;
        });
    }

    public record StudyState(UUID sessionId, UUID recitationId) {
    }

    public java.util.Optional<StudyState> studyState(UUID ownerId, UUID conversationId) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                        "select current_session_id, last_recitation_id from app.conversations "
                                + "where id = ? and owner_id = ?",
                        (rs, i) -> new StudyState(
                                rs.getObject("current_session_id", UUID.class),
                                rs.getObject("last_recitation_id", UUID.class)),
                        conversationId, ownerId)
                .stream().findFirst());
    }

    public void setStudyState(UUID ownerId, UUID conversationId, UUID sessionId, UUID recitationId) {
        tenantJdbc.inTenant(ownerId, jdbc -> {
            if (sessionId != null) {
                jdbc.update("update app.conversations set current_session_id = ?, updated_at = now() "
                        + "where id = ? and owner_id = ?", sessionId, conversationId, ownerId);
            }
            if (recitationId != null) {
                jdbc.update("update app.conversations set last_recitation_id = ?, updated_at = now() "
                        + "where id = ? and owner_id = ?", recitationId, conversationId, ownerId);
            }
            return null;
        });
    }

    public List<Message> messages(UUID ownerId, UUID conversationId, int limit) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                "select id, role, content, meta::text as meta, created_at "
                        + "from app.conversation_messages "
                        + "where conversation_id = ? and owner_id = ? "
                        + "order by created_at asc limit ?",
                (rs, i) -> new Message(
                        rs.getObject("id", UUID.class),
                        rs.getString("role"),
                        rs.getString("content"),
                        rs.getString("meta"),
                        rs.getTimestamp("created_at").toInstant().toString()),
                conversationId, ownerId, limit));
    }
}
