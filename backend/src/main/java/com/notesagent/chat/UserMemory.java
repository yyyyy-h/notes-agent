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
            and (m.note_revision is null or exists (
                select 1 from app.note_memory_sources s where s.id = m.source_note_id and s.owner_id = m.owner_id
                    and s.memory_revision = m.note_revision
            ))
            """;
    private static final String SUPERSEDED = """
            (m.note_revision is not null and exists (select 1 from app.user_memory newer
                join app.note_memory_sources source on source.id = newer.origin_note_id and source.owner_id = newer.owner_id
                where newer.owner_id = m.owner_id and newer.supersedes = m.id and newer.state = 'confirmed'
                    and newer.kind = 'recent'
                    and (newer.note_revision is null or newer.note_revision = source.memory_revision)))
            """;
    private static final String SELECT = """
            select m.id, m.kind, m.content, m.state, m.observed_on, m.source_note_id, m.source_message_id,
                m.evidence, n.title as note_title, msg.conversation_id, m.expires_on, m.note_revision,
                m.note_revision is not null as automatic,
            """ + SUPERSEDED + " as superseded " + """
            from app.user_memory m left join app.notes n on n.id = m.source_note_id and n.owner_id = m.owner_id
            left join app.conversation_messages msg on msg.id = m.source_message_id and msg.owner_id = m.owner_id
            where m.owner_id = ? and m.state <> 'dismissed'
                and (m.evidence is null or m.source_message_id is not null or m.origin_note_id is not null)
            """;
    public record Entry(UUID id, String kind, String content, String state, LocalDate observedOn,
                        UUID sourceNoteId, String sourceNoteTitle, UUID sourceMessageId, UUID conversationId, String evidence,
                        LocalDate expiresOn, boolean automatic, boolean superseded,
                        @com.fasterxml.jackson.annotation.JsonIgnore UUID noteRevision) {}

    private final TenantAwareJdbc db;

    public UserMemory(TenantAwareJdbc db) {
        this.db = db;
    }

    public Map<String, Object> settings(UUID owner) {
        return Map.of("entries", db.inTenant(owner, sql -> sql.query(SELECT + VISIBLE
                        + " order by m.updated_at desc, m.id", UserMemory::read, owner)),
                "notebookIds", db.inTenant(owner, sql -> sql.query("""
                        select id from app.notebooks where owner_id = ? and use_for_personal_context order by id
                        """, (r, i) -> r.getObject(1, UUID.class), owner)),
                "automaticNotebookIds", db.inTenant(owner, sql -> sql.query("""
                        select id from app.notebooks where owner_id = ? and auto_update_memory order by id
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
                and m.state = 'confirmed' and m.kind = 'recent' and not
                """ + SUPERSEDED + """
                and m.observed_on <= coalesce(cast(? as date), timezone(coalesce(n.memory_zone, 'UTC'), now())::date)
                and coalesce(m.expires_on, m.observed_on + 14) >=
                    coalesce(cast(? as date), timezone(coalesce(n.memory_zone, 'UTC'), now())::date)
                order by m.observed_on desc, m.updated_at desc, m.id limit 40
                """, UserMemory::read, owner, today, today));
    }

    public List<Map<String, Object>> recentContext(UUID owner, LocalDate today) {
        return confirmedRecent(owner, today).stream().limit(8).map(UserMemory::agentContext).toList();
    }

    public static Map<String, Object> agentContext(Entry entry) {
        var item = new java.util.LinkedHashMap<String, Object>();
        item.put("kind", entry.kind());
        item.put("content", entry.content());
        item.put("observedOn", entry.observedOn().toString());
        if (entry.expiresOn() != null) item.put("expiresOn", entry.expiresOn().toString());
        if (entry.sourceNoteId() != null) {
            item.put("noteId", entry.sourceNoteId());
            item.put("noteTitle", entry.sourceNoteTitle());
        }
        return item;
    }

    public static Map<String, Object> graphEntry(Entry entry) {
        var item = agentContext(entry);
        item.put("memoryId", entry.id());
        if (entry.sourceMessageId() != null) item.put("messageId", entry.sourceMessageId());
        if (entry.noteRevision() != null) item.put("sourceVersion", entry.noteRevision());
        return item;
    }

    public List<Map<String, Object>> nodeRecentContext(UUID owner, LocalDate today) {
        return confirmedRecent(owner, today).stream().limit(8).map(UserMemory::graphEntry).toList();
    }

    public List<Map<String, Object>> graphContext(UUID owner) {
        return java.util.stream.Stream.concat(confirmed(owner).stream(), confirmedRecent(owner, null).stream())
                .map(UserMemory::graphEntry).toList();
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

    public void setAutomaticNotebook(UUID owner, UUID notebook, boolean enabled) {
        if (db.inTenant(owner, sql -> sql.update("""
                update app.notebooks set auto_update_memory = ? where owner_id = ? and id = ?
                """, enabled, owner, notebook)) == 0) throw missing();
    }

    public void pauseAutomaticNote(UUID owner, UUID note, boolean paused) {
        if (db.inTenant(owner, sql -> sql.update("""
                update app.notes set auto_memory_paused = ? where owner_id = ? and id = ? and deleted_at is null
                """, paused, owner, note)) == 0) throw missing();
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
                        source_note_id = ?, note_revision = null,
                        expires_on = case when ? <> 'recent' then null when observed_on = ? then expires_on
                            when origin_note_id is not null then cast(? as date) + 6 else null end,
                        updated_at = now()
                    where id = ? and owner_id = ? and state <> 'dismissed'
                    """, kind, content.strip(), observedOn, note, kind, observedOn, observedOn, id, owner) == 0) throw missing();
            return null;
        });
    }

    public void remove(UUID owner, UUID id) {
        if (db.inTenant(owner, sql -> sql.update("""
                update app.user_memory set state = 'dismissed',
                    evidence = case when origin_note_id is null then null else evidence end, updated_at = now()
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
                row.getString("evidence"), row.getObject("expires_on", LocalDate.class),
                row.getBoolean("automatic"), row.getBoolean("superseded"), row.getObject("note_revision", UUID.class));
    }

    private static ApiException missing() {
        return new ApiException(404, "MEMORY_SOURCE_NOT_FOUND", "记忆或来源不存在");
    }
}
