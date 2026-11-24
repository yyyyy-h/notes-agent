package com.notesagent.embedding;

import com.notesagent.tenant.TenantAwareJdbc;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;

/** 术语向量的存取与相似度查询（pgvector 的 `<=>` 余弦距离）。 */
@Repository
public class TermEmbeddingRepository {

    public record SimilarTerm(UUID termId, String display, double similarity) {
    }

    public record MissingTerm(UUID termId, String display) {
    }

    private final TenantAwareJdbc tenantJdbc;

    public TermEmbeddingRepository(TenantAwareJdbc tenantJdbc) {
        this.tenantJdbc = tenantJdbc;
    }

    public Optional<String> modelOf(UUID ownerId, UUID termId) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                        "select model from app.term_embeddings where owner_id = ? and term_id = ?",
                        (rs, i) -> rs.getString("model"), ownerId, termId)
                .stream().findFirst());
    }

    public void upsert(UUID ownerId, UUID termId, String model, float[] vector, int dim) {
        String literal = toLiteral(vector);
        tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update(
                "insert into app.term_embeddings (term_id, owner_id, model, dim, embedding) "
                        + "values (?, ?, ?, ?, ?::vector) "
                        + "on conflict (term_id) do update set model = excluded.model, "
                        + "dim = excluded.dim, embedding = excluded.embedding, updated_at = now()",
                termId, ownerId, model, dim, literal));
    }

    /** 与给定向量最相近的其他术语（排除自己）。 */
    public List<SimilarTerm> similar(UUID ownerId, UUID termId, float[] vector, int k) {
        String literal = toLiteral(vector);
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                "select t.id, n.display, 1 - (e.embedding <=> ?::vector) as sim "
                        + "from app.term_embeddings e "
                        + "join app.terms t on t.id = e.term_id "
                        + "join app.term_names n on n.term_id = t.id and n.kind = 'canonical' "
                        + "where e.owner_id = ? and t.id <> ? and t.archived_at is null "
                        + "order by e.embedding <=> ?::vector asc limit ?",
                (rs, i) -> new SimilarTerm(
                        rs.getObject("id", UUID.class),
                        rs.getString("display"),
                        rs.getDouble("sim")),
                literal, ownerId, termId, literal, k));
    }

    /** 该用户所有术语的向量（图谱语义布局用）。 */
    public java.util.Map<UUID, float[]> allVectors(UUID ownerId) {
        return tenantJdbc.inTenant(ownerId, jdbc -> {
            java.util.Map<UUID, float[]> out = new java.util.LinkedHashMap<>();
            jdbc.query("select term_id, embedding::text as vec from app.term_embeddings "
                            + "where owner_id = ?",
                    (rs, i) -> {
                        out.put(rs.getObject("term_id", UUID.class), parse(rs.getString("vec")));
                        return null;
                    },
                    ownerId);
            return out;
        });
    }

    /** pgvector 文本 → float[]（"[0.1,0.2,...]"）。 */
    private static float[] parse(String text) {
        String body = text.trim();
        if (body.startsWith("[")) {
            body = body.substring(1);
        }
        if (body.endsWith("]")) {
            body = body.substring(0, body.length() - 1);
        }
        if (body.isBlank()) {
            return new float[0];
        }
        String[] parts = body.split(",");
        float[] v = new float[parts.length];
        for (int i = 0; i < parts.length; i++) {
            v[i] = Float.parseFloat(parts[i].trim());
        }
        return v;
    }

    /** 用一段文本的向量找最相近的术语（不排除任何术语）。 */
    public List<SimilarTerm> similarTo(UUID ownerId, float[] vector, int k) {
        String literal = toLiteral(vector);
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                "select t.id, n.display, 1 - (e.embedding <=> ?::vector) as sim "
                        + "from app.term_embeddings e "
                        + "join app.terms t on t.id = e.term_id "
                        + "join app.term_names n on n.term_id = t.id and n.kind = 'canonical' "
                        + "where e.owner_id = ? and t.archived_at is null "
                        + "order by e.embedding <=> ?::vector asc limit ?",
                (rs, i) -> new SimilarTerm(
                        rs.getObject("id", UUID.class),
                        rs.getString("display"),
                        rs.getDouble("sim")),
                literal, ownerId, literal, k));
    }

    /** 还没有向量的术语（分批回填用）。 */
    public List<MissingTerm> missing(UUID ownerId, int limit) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                "select t.id, n.display from app.terms t "
                        + "join app.term_names n on n.term_id = t.id and n.kind = 'canonical' "
                        + "left join app.term_embeddings e on e.term_id = t.id "
                        + "where t.owner_id = ? and t.archived_at is null and e.term_id is null "
                        + "order by t.created_at asc limit ?",
                (rs, i) -> new MissingTerm(
                        rs.getObject("id", UUID.class),
                        rs.getString("display")),
                ownerId, limit));
    }

    public long countMissing(UUID ownerId) {
        Long n = tenantJdbc.inTenant(ownerId, jdbc -> jdbc.queryForObject(
                "select count(*) from app.terms t "
                        + "left join app.term_embeddings e on e.term_id = t.id "
                        + "where t.owner_id = ? and t.archived_at is null and e.term_id is null",
                Long.class, ownerId));
        return n == null ? 0 : n;
    }

    /** pgvector 的文本字面量：[0.1,0.2,...] */
    private static String toLiteral(float[] vector) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(vector[i]);
        }
        return sb.append(']').toString();
    }
}
