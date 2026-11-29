package com.notesagent.embedding;

import com.notesagent.tenant.TenantAwareJdbc;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Repository;

/** 笔记向量的存取（受 RLS 约束，只走 TenantAwareJdbc）。 */
@Repository
public class NoteEmbeddingRepository {

    private final TenantAwareJdbc tenantJdbc;

    public NoteEmbeddingRepository(TenantAwareJdbc tenantJdbc) {
        this.tenantJdbc = tenantJdbc;
    }

    /** 一条命中的笔记。 */
    public record Hit(UUID noteId, String title, String snippet, double similarity,
                      String source, Instant updatedAt) {
    }

    public void upsert(UUID ownerId, UUID noteId, String model, float[] vector) {
        String literal = toLiteral(vector);
        tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update(
                "insert into app.note_embeddings (note_id, owner_id, model, dim, embedding) "
                        + "values (?, ?, ?, ?, cast(? as vector)) "
                        + "on conflict (note_id) do update set model = excluded.model, "
                        + "dim = excluded.dim, embedding = excluded.embedding, updated_at = now()",
                noteId, ownerId, model, vector.length, literal));
    }

    /** 还没有向量的笔记（懒回填用）。 */
    public List<UUID> missingNoteIds(UUID ownerId, int limit) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                "select n.id from app.notes n "
                        + "left join app.note_embeddings e on e.note_id = n.id "
                        + "where n.owner_id = ? and n.deleted_at is null and e.note_id is null "
                        + "order by n.updated_at desc limit ?",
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
        String literal = toLiteral(vector);
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                "select n.id, n.title, n.source, n.updated_at, "
                        + "left(regexp_replace(n.body, '<[^>]*>', '', 'g'), 240) as snippet, "
                        + "1 - (e.embedding <=> cast(? as vector)) as sim "
                        + "from app.note_embeddings e "
                        + "join app.notes n on n.id = e.note_id "
                        + "where e.owner_id = ? and n.deleted_at is null and n.status = 'active' "
                        + (agentOnly ? "and n.source = 'agent' " : "")
                        + "order by e.embedding <=> cast(? as vector) asc limit ?",
                (rs, i) -> new Hit(
                        rs.getObject("id", UUID.class),
                        rs.getString("title"),
                        rs.getString("snippet"),
                        rs.getDouble("sim"),
                        rs.getString("source"),
                        rs.getTimestamp("updated_at").toInstant()),
                literal, ownerId, literal, limit));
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
