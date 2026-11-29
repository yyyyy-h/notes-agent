package com.notesagent.chat;

import com.notesagent.tenant.TenantAwareJdbc;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 会话与消息的读写（全部走 TenantAwareJdbc，RLS 生效）。 */
@Repository
public class ConversationRepository {

    public record Conversation(UUID id, String title, String updatedAt, int messageCount) {
    }

    public record Message(UUID id, String role, String content, String meta, String createdAt) {
    }

    public record NoteSource(UUID noteId, String title, String excerpt) {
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

    public void insertFromNote(UUID ownerId, UUID id, String title, UUID noteId, String excerpt) {
        tenantJdbc.inTenant(ownerId, jdbc -> {
            jdbc.update("insert into app.conversations (id, owner_id, title) values (?, ?, ?)",
                    id, ownerId, title);
            jdbc.update("""
                    insert into app.conversation_messages (id, conversation_id, owner_id, role, content, meta)
                    values (?, ?, ?, 'you', ?, jsonb_build_object('sourceNoteId', cast(? as text)))
                    """, UUID.randomUUID(), id, ownerId, excerpt, noteId.toString());
            return null;
        });
    }

    public Optional<NoteSource> noteSource(UUID ownerId, UUID conversationId) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query("""
                        select n.id, n.title, m.content
                        from app.conversation_messages m
                        join app.notes n on n.id::text = m.meta->>'sourceNoteId' and n.owner_id = m.owner_id
                        where m.conversation_id = ? and m.owner_id = ? and n.status = 'active'
                        order by m.created_at, m.id limit 1
                        """, (rs, i) -> new NoteSource(rs.getObject("id", UUID.class),
                        rs.getString("title"), rs.getString("content")), conversationId, ownerId)
                .stream().findFirst());
    }

    public boolean updatePlan(UUID ownerId, UUID conversationId, UUID messageId,
                              String state, UUID sessionId) {
        return tenantJdbc.inTenant(ownerId, jdbc -> {
            int updated = jdbc.update("""
                    update app.conversation_messages
                    set meta = jsonb_set(meta, '{state}', to_jsonb(cast(? as text)))
                    where id = ? and conversation_id = ? and owner_id = ?
                      and role = 'plan' and meta->>'state' = 'pending'
                    """, state, messageId, conversationId, ownerId);
            if (updated == 1 && sessionId != null) {
                jdbc.update("""
                        update app.conversation_messages
                        set meta = meta || jsonb_build_object('acceptedSessionId', cast(? as text),
                                                             'acceptedAt', statement_timestamp())
                        where id = ? and owner_id = ?
                        """, sessionId.toString(), messageId, ownerId);
                jdbc.update("""
                        update app.conversations set current_session_id = ?, last_recitation_id = null,
                            updated_at = now() where id = ? and owner_id = ?
                        """, sessionId, conversationId, ownerId);
            }
            return updated == 1;
        });
    }

    public record AcceptedPlan(UUID versionId, UUID sessionId, String json) {
    }

    public Optional<AcceptedPlan> acceptedPlan(UUID ownerId, UUID conversationId) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query("""
                select m.id, c.current_session_id, (m.meta->'plan')::text
                from app.conversations c
                join app.conversation_messages m on m.conversation_id = c.id and m.owner_id = c.owner_id
                where c.id = ? and c.owner_id = ? and m.role = 'plan' and m.meta->>'state' = 'done'
                  and m.meta->>'acceptedSessionId' = c.current_session_id::text
                  and jsonb_typeof(m.meta->'plan') = 'object'
                order by m.meta->>'acceptedAt' desc nulls last, m.created_at desc, m.id desc
                limit 1
                """, (rs, row) -> new AcceptedPlan(rs.getObject(1, UUID.class),
                        rs.getObject(2, UUID.class), rs.getString(3)), conversationId, ownerId).stream().findFirst());
    }

    public Optional<AcceptedPlan> acceptedPlanVersion(UUID ownerId, UUID conversationId, UUID sessionId,
                                                       UUID versionId) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query("""
                select (meta->'plan')::text from app.conversation_messages
                where id = ? and conversation_id = ? and owner_id = ?
                  and role = 'plan' and meta->>'state' = 'done'
                  and meta->>'acceptedSessionId' = ? and jsonb_typeof(meta->'plan') = 'object'
                """, (rs, row) -> new AcceptedPlan(versionId, sessionId, rs.getString(1)),
                versionId, conversationId, ownerId, sessionId.toString()).stream().findFirst());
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
            insertMessage(jdbc, ownerId, conversationId, id, role, content, metaJson);
            return null;
        });
    }

    public boolean appendDialogueMessage(UUID ownerId, UUID conversationId, UUID expectedCheckpoint,
                                         UUID id, String content, String metaJson) {
        return tenantJdbc.inTenant(ownerId, jdbc -> {
            if (!matchesDialogueCheckpoint(jdbc, ownerId, conversationId, expectedCheckpoint)) return false;
            insertMessage(jdbc, ownerId, conversationId, id, "agent", content, metaJson);
            return true;
        });
    }

    public record StudyHandoff(String goal, String intentJson) {
    }

    public boolean saveStudyHandoff(UUID ownerId, UUID conversationId, UUID expectedCheckpoint,
                                    UUID id, String goal, String intentJson) {
        return tenantJdbc.inTenant(ownerId, jdbc -> {
            if (!matchesDialogueCheckpoint(jdbc, ownerId, conversationId, expectedCheckpoint)) return false;
            jdbc.update("""
                    insert into app.study_intent_handoffs (id, owner_id, conversation_id, goal, intent)
                    values (?, ?, ?, ?, cast(? as jsonb))
                    """, id, ownerId, conversationId, goal, intentJson);
            return true;
        });
    }

    public Optional<StudyHandoff> studyHandoff(UUID ownerId, UUID conversationId, UUID id) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query("""
                select goal, intent::text from app.study_intent_handoffs
                where id = ? and owner_id = ? and conversation_id = ?
                """, (rs, i) -> new StudyHandoff(rs.getString(1), rs.getString(2)),
                id, ownerId, conversationId).stream().findFirst());
    }

    private boolean matchesDialogueCheckpoint(JdbcTemplate jdbc, UUID ownerId, UUID conversationId,
                                             UUID expectedCheckpoint) {
        if (jdbc.query("select id from app.conversations where id = ? and owner_id = ? for update",
                (rs, i) -> rs.getObject(1, UUID.class), conversationId, ownerId).isEmpty()) return false;
        UUID current = jdbc.query("""
                    select id from app.conversation_messages
                    where conversation_id = ? and owner_id = ?
                      and ((role = 'agent' and jsonb_typeof(meta->'discussion') = 'object')
                        or (role = 'plan' and meta->>'state' = 'done'))
                    order by created_at desc, id desc limit 1
                    """, (rs, i) -> rs.getObject(1, UUID.class), conversationId, ownerId)
                .stream().findFirst().orElse(null);
        return Objects.equals(current, expectedCheckpoint);
    }

    private void insertMessage(JdbcTemplate jdbc, UUID ownerId, UUID conversationId, UUID id, String role,
                               String content, String metaJson) {
        jdbc.update("""
                insert into app.conversation_messages (id, conversation_id, owner_id, role, content, meta)
                values (?, ?, ?, ?, ?, cast(? as jsonb))
                """, id, conversationId, ownerId, role, content, metaJson);
        jdbc.update("update app.conversations set updated_at = now() where id = ? and owner_id = ?",
                conversationId, ownerId);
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
                """
                select id, role, content, meta::text as meta, created_at from (
                    select id, role, content, meta, created_at from app.conversation_messages
                    where conversation_id = ? and owner_id = ?
                    order by created_at desc, id desc limit ?
                ) recent order by created_at, id
                """,
                (rs, i) -> new Message(
                        rs.getObject("id", UUID.class),
                        rs.getString("role"),
                        rs.getString("content"),
                        rs.getString("meta"),
                        rs.getTimestamp("created_at").toInstant().toString()),
                conversationId, ownerId, limit));
    }

    /** Transport guard for dialogue. The Python Harness applies the model-token budget. */
    public List<Message> messagesForDialogue(UUID ownerId, UUID conversationId) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query("""
                select id, role, content, meta::text as meta, created_at from (
                    select id, role, content, meta, created_at,
                           sum(octet_length(content) + coalesce(octet_length(meta::text), 0) + 64)
                               over (order by created_at desc, id desc) as bytes
                    from app.conversation_messages
                    where conversation_id = ? and owner_id = ? and role in ('you', 'agent', 'plan')
                ) history
                where bytes <= ?
                order by created_at, id
                """,
                (rs, i) -> new Message(rs.getObject("id", UUID.class), rs.getString("role"),
                        rs.getString("content"), rs.getString("meta"),
                        rs.getTimestamp("created_at").toInstant().toString()),
                conversationId, ownerId, 16 * 1024 * 1024));
    }

    public Optional<String> lessonExplanation(UUID ownerId, UUID conversationId, UUID termId) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query("""
                select content from app.conversation_messages
                where owner_id = ? and conversation_id = ? and role = 'agent'
                  and meta->>'lessonTermId' = ?
                order by created_at desc, id desc limit 1
                """, (rs, row) -> rs.getString(1), ownerId, conversationId, termId.toString())
                .stream().findFirst());
    }
}
