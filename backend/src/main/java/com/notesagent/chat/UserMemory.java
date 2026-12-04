package com.notesagent.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.notesagent.api.ApiException;
import com.notesagent.tenant.TenantAwareJdbc;
import com.notesagent.notes.Note;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Repository;

@Repository
public class UserMemory {
    private static final Set<String> KINDS = Set.of("preference", "constraint", "interest", "tendency", "recent");
    private static final String VISIBLE = """
            and (m.source_note_id is null or exists (
                select 1 from app.notes n left join app.notebooks b on b.id = n.notebook_id and b.owner_id = n.owner_id
                where n.id = m.source_note_id and n.owner_id = m.owner_id
                    and n.deleted_at is null and n.status = 'active'
                    and coalesce(n.personal_context, b.use_for_personal_context, false)
            ))
            """;
    private static final String SELECT = """
            select m.id, m.kind, m.content, m.state, m.observed_on, m.source_note_id, m.source_message_id,
                m.evidence, n.title as note_title, msg.conversation_id
            from app.user_memory m left join app.notes n on n.id = m.source_note_id and n.owner_id = m.owner_id
            left join app.conversation_messages msg on msg.id = m.source_message_id and msg.owner_id = m.owner_id
            where m.owner_id = ? and m.state <> 'dismissed'
                and (m.state = 'confirmed' or cardinality(m.supporting_messages) >= 2)
                and (m.evidence is null or m.source_message_id is not null)
            """;
    public record Entry(UUID id, String kind, String content, String state, LocalDate observedOn,
                        UUID sourceNoteId, String sourceNoteTitle, UUID sourceMessageId, UUID conversationId, String evidence) {}

    private final TenantAwareJdbc db;

    public UserMemory(TenantAwareJdbc db) {
        this.db = db;
    }

    public Map<String, Object> settings(UUID owner) {
        return Map.of("entries", db.inTenant(owner, sql -> sql.query(SELECT + VISIBLE
                        + " order by m.updated_at desc, m.id", UserMemory::read, owner)),
                "notebookIds", db.inTenant(owner, sql -> sql.query("""
                        select id from app.notebooks where owner_id = ? and use_for_personal_context order by id
                        """, (r, i) -> r.getObject(1, UUID.class), owner)));
    }

    public List<Entry> confirmed(UUID owner) {
        return db.inTenant(owner, sql -> sql.query(SELECT + VISIBLE + """
                and m.state = 'confirmed' and m.kind <> 'recent'
                order by m.observed_on desc, m.updated_at desc, m.id limit 40
                """, UserMemory::read, owner));
    }

    public List<Entry> confirmedRecent(UUID owner, LocalDate today) {
        return db.inTenant(owner, sql -> sql.query(SELECT + VISIBLE + """
                and m.state = 'confirmed' and m.kind = 'recent' and m.observed_on between ? and ?
                order by m.observed_on desc, m.updated_at desc, m.id limit 40
                """, UserMemory::read, owner, today.minusDays(14), today));
    }

    public static Map<String, Object> agentContext(Entry entry) {
        var item = new java.util.LinkedHashMap<String, Object>();
        item.put("kind", entry.kind());
        item.put("content", entry.content());
        item.put("observedOn", entry.observedOn().toString());
        if (entry.sourceNoteId() != null) {
            item.put("noteId", entry.sourceNoteId());
            item.put("noteTitle", entry.sourceNoteTitle());
        }
        return item;
    }

    public boolean hasPersonalNotebooks(UUID owner) {
        return db.inTenant(owner, sql -> sql.queryForObject("""
                select exists(select 1 from app.notebooks where owner_id = ? and use_for_personal_context)
                    or exists(select 1 from app.notes where owner_id = ? and personal_context = true
                        and deleted_at is null and status = 'active')
                """, Boolean.class, owner, owner));
    }

    public boolean allowsPersonalNote(Note note) {
        return Boolean.TRUE.equals(db.inTenant(note.ownerId(), sql -> sql.queryForObject("""
                select exists(select 1 from app.notes n left join app.notebooks b on b.id = n.notebook_id
                    and b.owner_id = n.owner_id
                    where n.id = ? and n.owner_id = ? and n.deleted_at is null and n.status = 'active'
                    and coalesce(n.personal_context, b.use_for_personal_context, false))
                """, Boolean.class, note.id(), note.ownerId())));
    }

    public void setNote(UUID owner, UUID note, Boolean enabled) {
        if (db.inTenant(owner, sql -> sql.update("""
                update app.notes set personal_context = ? where id = ? and owner_id = ?
                    and deleted_at is null and status = 'active'
                """, enabled, note, owner)) == 0) throw missing();
    }

    public void setNotebook(UUID owner, UUID notebook, boolean enabled) {
        if (db.inTenant(owner, sql -> sql.update("""
                update app.notebooks set use_for_personal_context = ? where id = ? and owner_id = ?
                """, enabled, notebook, owner)) == 0) throw missing();
    }

    public void save(UUID owner, UUID id, String kind, String content, LocalDate observedOn, UUID note) {
        db.inTenant(owner, sql -> {
            if (note != null && !Boolean.TRUE.equals(sql.queryForObject("""
                    select exists(select 1 from app.notes n left join app.notebooks b on b.id = n.notebook_id
                        and b.owner_id = n.owner_id
                        where n.id = ? and n.owner_id = ? and n.deleted_at is null and n.status = 'active'
                        and coalesce(n.personal_context, b.use_for_personal_context, false))
                    """, Boolean.class, note, owner))) throw missing();
            if (id == null) {
                sql.update("""
                        insert into app.user_memory(id,owner_id,kind,content,state,observed_on,source_note_id)
                        values (?,?,?,?,'confirmed',?,?)
                        """, UUID.randomUUID(), owner, kind, content.strip(), observedOn, note);
            } else if (sql.update("""
                    update app.user_memory set kind = ?, content = ?, state = 'confirmed', observed_on = ?,
                        source_note_id = ?, updated_at = now()
                    where id = ? and owner_id = ? and state <> 'dismissed'
                    """, kind, content.strip(), observedOn, note, id, owner) == 0) throw missing();
            return null;
        });
    }

    public void remove(UUID owner, UUID id) {
        if (db.inTenant(owner, sql -> sql.update("""
                update app.user_memory set state = 'dismissed', evidence = null, updated_at = now()
                where id = ? and owner_id = ? and state <> 'dismissed'
                """, id, owner)) == 0) throw missing();
    }

    public void recordSignal(UUID owner, UUID message, String text, LocalDate today, JsonNode signal) {
        String kind = signal.path("kind").asText();
        String content = signal.path("content").asText().strip();
        String evidence = signal.path("evidence").asText().strip();
        if (message == null || !KINDS.contains(kind) || content.isEmpty() || content.length() > 500
                || evidence.length() < 2 || evidence.length() > 240 || !text.contains(evidence)) return;
        String state = signal.path("explicit").asBoolean() ? "confirmed" : "candidate";
        db.inTenant(owner, sql -> sql.update("""
                insert into app.user_memory as m
                    (id,owner_id,kind,content,state,observed_on,source_message_id,evidence,supporting_messages)
                values (?,?,?,?,?,?,?,?,array[cast(? as uuid)])
                on conflict (owner_id, kind, lower(content)) where source_message_id is not null do update set
                    supporting_messages = case when cardinality(m.supporting_messages) < 2
                          then array_append(m.supporting_messages, excluded.source_message_id) else m.supporting_messages end,
                    state = excluded.state, observed_on = excluded.observed_on,
                    source_message_id = excluded.source_message_id, evidence = excluded.evidence, updated_at = now()
                where m.state = 'candidate' and not (excluded.source_message_id = any(m.supporting_messages))
                """, UUID.randomUUID(), owner, kind, content, state, today, message, evidence, message));
    }

    private static Entry read(ResultSet row, int index) throws SQLException {
        return new Entry(row.getObject("id", UUID.class), row.getString("kind"), row.getString("content"),
                row.getString("state"), row.getObject("observed_on", LocalDate.class),
                row.getObject("source_note_id", UUID.class), row.getString("note_title"),
                row.getObject("source_message_id", UUID.class), row.getObject("conversation_id", UUID.class),
                row.getString("evidence"));
    }

    private static ApiException missing() {
        return new ApiException(404, "MEMORY_SOURCE_NOT_FOUND", "记忆或来源不存在");
    }
}
