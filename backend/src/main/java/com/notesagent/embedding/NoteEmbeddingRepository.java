package com.notesagent.embedding;

import com.notesagent.tenant.TenantAwareJdbc;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Repository;

/** 笔记向量的存取（受 RLS 约束，只走 TenantAwareJdbc）。 */
@Repository
public class NoteEmbeddingRepository {
    private static final String BODY = "regexp_replace(n.body, '<[^>]*>', ' ', 'g')";
    private static final String HASH = "md5(n.title || chr(10) || n.body)";
    private static final String LEGACY_SHORT = "e.source_hash is null and char_length(" + BODY + ") <= 2000";

    private final TenantAwareJdbc tenantJdbc;

    public NoteEmbeddingRepository(TenantAwareJdbc tenantJdbc) {
        this.tenantJdbc = tenantJdbc;
    }

    /** 一条命中的笔记。 */
    public record Hit(UUID noteId, String title, String snippet, double similarity,
                      String source, Instant updatedAt, Instant createdAt, boolean truncated, String summary) {
    }

    private static final String NOTE_COLUMNS = "select n.id, n.title, n.source, n.updated_at, n.created_at, "
            + "left(" + BODY + ", 1000) as snippet, char_length(" + BODY + ") > 1000 as truncated, ";

    public void upsert(UUID ownerId, UUID noteId, String model, float[] vector) {
        String literal = toLiteral(vector);
        tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update(
                "insert into app.note_embeddings (note_id, owner_id, model, dim, embedding) "
                        + "values (?, ?, ?, ?, cast(? as vector)) "
                        + "on conflict (note_id) do update set model = excluded.model, "
                        + "dim = excluded.dim, embedding = excluded.embedding, updated_at = now()",
                noteId, ownerId, model, vector.length, literal));
    }

    public boolean upsertCurrent(UUID ownerId, com.notesagent.notes.Note note, String model, float[] vector, String summary) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update("""
                insert into app.note_embeddings (note_id, owner_id, model, dim, embedding, source_hash, summary)
                select n.id, n.owner_id, ?, ?, cast(? as vector), md5(n.title || chr(10) || n.body), ?
                from app.notes n where n.id = ? and n.owner_id = ? and n.deleted_at is null
                    and n.status = 'active' and n.title = ? and n.body = ?
                for update of n
                on conflict (note_id) do update set model = excluded.model, dim = excluded.dim,
                    embedding = excluded.embedding, source_hash = excluded.source_hash, summary = excluded.summary,
                    updated_at = now()
                """, model, vector.length, toLiteral(vector), summary, note.id(), ownerId, note.title(), note.body())) > 0;
    }

    public boolean hasCurrentSummary(UUID owner, com.notesagent.notes.Note note) {
        return Boolean.TRUE.equals(tenantJdbc.inTenant(owner, jdbc -> jdbc.queryForObject("""
                select exists (select 1 from app.note_embeddings where owner_id = ? and note_id = ?
                    and source_hash = md5(? || chr(10) || ?) and summary is not null)
                """, Boolean.class, owner, note.id(), note.title(), note.body())));
    }

    /** 还没有向量的笔记（懒回填用）。 */
    public List<UUID> missingNoteIds(UUID ownerId, int limit) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                "select n.id from app.notes n "
                        + "left join app.note_embeddings e on e.note_id = n.id "
                        + "where n.owner_id = ? and n.deleted_at is null and n.status = 'active' "
                        + "and (e.note_id is null or (e.source_hash is distinct from " + HASH
                        + " and not (" + LEGACY_SHORT + "))) "
                        + "order by n.updated_at desc, n.id limit ?",
                (rs, i) -> rs.getObject("id", UUID.class), ownerId, limit));
    }

    /** 删掉已经不属于任何笔记的向量（笔记软删除后）。 */
    public void pruneOrphans(UUID ownerId) {
        tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update(
                "delete from app.note_embeddings e "
                        + "where e.owner_id = ? and not exists ("
                        + "  select 1 from app.notes n where n.id = e.note_id and n.deleted_at is null)",
                ownerId));
    }

    /** 向量检索：返回最相近的笔记（带标题与摘要，供前端/模型引用）。 */
    public List<Hit> search(UUID ownerId, float[] vector, int limit) {
        return search(ownerId, vector, limit, false);
    }

    public List<Hit> search(UUID ownerId, float[] vector, int limit, boolean agentOnly) {
        return search(ownerId, vector, limit, agentOnly, null);
    }

    public List<Hit> search(UUID ownerId, float[] vector, int limit, boolean agentOnly, NoteDateRange range) {
        String literal = toLiteral(vector);
        var args = new ArrayList<Object>(List.of(literal, ownerId));
        if (range != null) {
            args.add(Timestamp.from(range.start()));
            args.add(Timestamp.from(range.end()));
        }
        args.add(literal);
        args.add(limit);
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                NOTE_COLUMNS
                        + "e.summary, 1 - (e.embedding <=> cast(? as vector)) as sim "
                        + "from app.note_embeddings e "
                        + "join app.notes n on n.id = e.note_id "
                        + "where e.owner_id = ? and n.deleted_at is null and n.status = 'active' "
                        + "and (e.source_hash = " + HASH + " or (" + LEGACY_SHORT + ")) "
                        + (agentOnly ? "and n.source = 'agent' " : "")
                        + (range == null ? "" : datePredicate(range))
                        + "order by e.embedding <=> cast(? as vector) asc limit ?",
                NoteEmbeddingRepository::mapHit, args.toArray()));
    }

    public List<Hit> listByDate(UUID ownerId, NoteDateRange range, int limit) {
        return listByDate(ownerId, range, limit, false);
    }

    /** Literal matches over the current note, including notes awaiting vector indexing. */
    public List<Hit> keywords(UUID owner, String query, List<String> terms, int limit,
                              boolean agentOnly, NoteDateRange range) {
        if (terms.isEmpty()) return List.of();
        var args = new ArrayList<Object>();
        args.add(query.strip());
        args.add(terms.toArray(String[]::new));
        args.add(owner);
        if (range != null) {
            args.add(Timestamp.from(range.start()));
            args.add(Timestamp.from(range.end()));
        }
        args.add(limit);
        String sql = """
                with q as (select lower(?) as phrase, cast(? as text[]) as terms),
                candidates as (
                """ + NOTE_COLUMNS + "e.summary, lower(n.title) as heading, lower(" + BODY + ") as content "
                + "from app.notes n left join app.note_embeddings e on e.note_id=n.id and e.source_hash=" + HASH
                + " where n.owner_id=? and n.deleted_at is null and n.status='active' "
                + (agentOnly ? "and n.source='agent' " : "") + (range == null ? "" : datePredicate(range))
                + """
                ), scored as (
                    select c.*, case
                        when heading = phrase then 1.0
                        when strpos(heading, phrase) > 0 then 0.98
                        when strpos(content, phrase) > 0 then 0.95
                        else matches.coverage end as sim
                    from candidates c cross join q cross join lateral (
                        select avg(case when strpos(heading, term) > 0 then 0.90
                                        when strpos(content, term) > 0 then 0.80 else 0 end) as coverage
                        from unnest(q.terms) term
                    ) matches
                )
                select * from scored where sim >= 0.45 order by sim desc, updated_at desc, id limit ?
                """;
        return tenantJdbc.inTenant(owner, jdbc -> jdbc.query(sql, NoteEmbeddingRepository::mapHit, args.toArray()));
    }

    public List<Hit> listByDate(UUID ownerId, NoteDateRange range, int limit, boolean personal) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                NOTE_COLUMNS + "e.summary, 1.0 as sim from app.notes n "
                        + "left join app.note_embeddings e on e.note_id = n.id and e.source_hash = " + HASH + " "
                        + "where n.owner_id = ? and n.deleted_at is null and n.status = 'active' "
                        + (personal ? """
                        and coalesce(n.personal_context, exists (select 1 from app.notebooks b where b.id = n.notebook_id
                            and b.owner_id = n.owner_id and b.use_for_personal_context))
                        """ : "")
                        + datePredicate(range) + "order by " + range.column() + " desc, n.id limit ?",
                NoteEmbeddingRepository::mapHit, ownerId, Timestamp.from(range.start()), Timestamp.from(range.end()), limit));
    }

    private static String datePredicate(NoteDateRange range) {
        return "and " + range.column() + " >= ? and " + range.column() + " < ? ";
    }

    private static Hit mapHit(ResultSet rs, int row) throws SQLException {
        return new Hit(rs.getObject("id", UUID.class), rs.getString("title"), rs.getString("snippet"),
                rs.getDouble("sim"), rs.getString("source"), rs.getTimestamp("updated_at").toInstant(),
                rs.getTimestamp("created_at").toInstant(), rs.getBoolean("truncated"), rs.getString("summary"));
    }

    /** float[] → pgvector 字面量 "[0.1,0.2,...]"。 */
    static String toLiteral(float[] vector) {
        StringBuilder sb = new StringBuilder(vector.length * 10);
        sb.append('[');
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(vector[i]);
        }
        sb.append(']');
        return sb.toString();
    }
}
