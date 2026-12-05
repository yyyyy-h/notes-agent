package com.notesagent.notes;

import com.notesagent.tenant.TenantAwareJdbc;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 笔记仓储。
 *
 * <p>两条纪律，缺一不可：
 * <ol>
 *   <li>**每条 SQL 都显式带 owner_id 条件**（第一层：应用层过滤）；</li>
 *   <li>**一律通过 {@link TenantAwareJdbc} 执行**，让事务内有 `app.uid`，
 *       RLS 策略才能生效（第二层：数据库兜底）。</li>
 * </ol>
 *
 * <p>为什么两层都要：漏写 where 是常见人为错误，RLS 能兜住；
 * 但 RLS 需要每个事务都正确设置 GUC，应用层条件能让"忘了设置"也不至于泄露。
 */
@Repository
public class NoteRepository {

    private final TenantAwareJdbc tenantJdbc;

    public NoteRepository(TenantAwareJdbc tenantJdbc) {
        this.tenantJdbc = tenantJdbc;
    }

    public void insert(UUID id, UUID ownerId, String title, String body) {
        insert(id, ownerId, title, body, null);
    }

    /** 指定笔记本（null = 未分类）。 */
    public void insert(UUID id, UUID ownerId, String title, String body, UUID notebookId) {
        insert(id, ownerId, title, body, notebookId, "markdown");
    }

    /** 指定正文格式（markdown | html）。 */
    public void insert(UUID id, UUID ownerId, String title, String body, UUID notebookId,
                       String bodyFormat) {
        insert(id, ownerId, title, body, notebookId, bodyFormat, "UTC");
    }

    public void insert(UUID id, UUID ownerId, String title, String body, UUID notebookId,
                       String bodyFormat, String timeZone) {
        tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update(
                "insert into app.notes (id, owner_id, title, body, notebook_id, body_format, memory_zone) "
                        + "values (?, ?, ?, ?, ?, ?, ?)",
                id, ownerId, title, body, notebookId,
                bodyFormat == null ? "markdown" : bodyFormat, timeZone == null ? "UTC" : timeZone));
    }

    /** Agent 草稿：带溯源与抽取结果（采用时才用）。 */
    public void insertDraft(UUID id, UUID ownerId, String title, String body, UUID termId,
                            String extractionJson, String provenanceJson) {
        tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update(
                "insert into app.notes (id, owner_id, title, body, status, source, term_id, "
                        + "extraction, provenance) "
                        + "values (?, ?, ?, ?, 'draft', 'agent', ?, cast(? as jsonb), cast(? as jsonb))",
                id, ownerId, title, body, termId, extractionJson, provenanceJson));
    }

    public Optional<Map<String, Object>> findRaw(UUID ownerId, UUID noteId) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.query(
                        "select id, title, body, status, source, term_id, extraction::text as extraction, "
                                + "(provenance->'mindMap')::text as mind_map, provenance->>'notebookName' as notebook_name "
                                + "from app.notes where id = ? and owner_id = ? and deleted_at is null",
                        (rs, i) -> {
                            Map<String, Object> m = new java.util.LinkedHashMap<>();
                            m.put("id", rs.getObject("id", UUID.class));
                            m.put("title", rs.getString("title"));
                            m.put("body", rs.getString("body"));
                            m.put("status", rs.getString("status"));
                            m.put("source", rs.getString("source"));
                            m.put("termId", rs.getObject("term_id", UUID.class));
                            m.put("extraction", rs.getString("extraction"));
                            m.put("mindMap", rs.getString("mind_map"));
                            m.put("notebookName", rs.getString("notebook_name"));
                            return m;
                        },
                        noteId, ownerId)
                .stream().findFirst());
    }

    public void markActive(UUID ownerId, UUID noteId) {
        tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update(
                "update app.notes set status = 'active', updated_at = now() "
                        + "where id = ? and owner_id = ? and status = 'draft'",
                noteId, ownerId));
    }

    public Optional<Note> findById(UUID ownerId, UUID noteId) {
        return tenantJdbc.inTenant(ownerId, jdbc -> {
            List<Note> rows = jdbc.query(
                    "select id, owner_id, title, body, body_format, status, source, term_id, notebook_id, "
                            + "created_at, updated_at, deleted_at, personal_context, auto_memory_paused, (provenance->'mindMap')::text as mind_map "
                            + "from app.notes where id = ? and owner_id = ? and deleted_at is null",
                    NoteRepository::mapRow, noteId, ownerId);
            return rows.stream().findFirst();
        });
    }

    public List<Note> list(UUID ownerId, int limit) {
        return list(ownerId, limit, null, false);
    }

    /**
     * @param notebookId 指定笔记本
     * @param unfiledOnly 只看"未分类"（与 notebookId 互斥）
     */
    public List<Note> list(UUID ownerId, int limit, UUID notebookId, boolean unfiledOnly) {
        return list(ownerId, limit, notebookId, unfiledOnly, false);
    }

    public List<Note> list(UUID ownerId, int limit, UUID notebookId, boolean unfiledOnly, boolean agentOnly) {
        StringBuilder sql = new StringBuilder(
                "select id, owner_id, title, body, body_format, status, source, term_id, notebook_id, "
                        + "created_at, updated_at, deleted_at, personal_context, auto_memory_paused, (provenance->'mindMap')::text as mind_map "
                        + "from app.notes where owner_id = ? and deleted_at is null ");
        if (agentOnly) {
            sql.append("and source = 'agent' ");
        } else if (unfiledOnly) {
            sql.append("and notebook_id is null and source = 'user' ");
        } else if (notebookId != null) {
            sql.append("and notebook_id = ? and source = 'user' ");
        }
        sql.append("order by updated_at desc limit ?");

        Object[] args = agentOnly || unfiledOnly || notebookId == null
                ? new Object[]{ownerId, limit}
                : new Object[]{ownerId, notebookId, limit};
        return tenantJdbc.inTenant(ownerId,
                jdbc -> jdbc.query(sql.toString(), NoteRepository::mapRow, args));
    }

    /** @return 受影响行数；0 表示不存在或不属于该用户 */
    public int update(UUID ownerId, UUID noteId, String title, String body) {
        return update(ownerId, noteId, title, body, null);
    }

    /** 正文 + 可选格式（null 表示不改格式）。 */
    public int update(UUID ownerId, UUID noteId, String title, String body, String bodyFormat) {
        return update(ownerId, noteId, title, body, bodyFormat, null);
    }

    public int update(UUID ownerId, UUID noteId, String title, String body, String bodyFormat, String timeZone) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update(
                "update app.notes set title = ?, body = ?, body_format = coalesce(?, body_format), "
                        + "memory_zone = coalesce(?, memory_zone), updated_at = now() "
                        + "where id = ? and owner_id = ? and deleted_at is null",
                title, body, bodyFormat, timeZone, noteId, ownerId));
    }

    /** 软删除。@return 受影响行数 */
    public int moveToNotebook(UUID ownerId, UUID noteId, UUID notebookId) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update(
                "update app.notes set notebook_id = ?, updated_at = now() "
                        + "where id = ? and owner_id = ? and deleted_at is null",
                notebookId, noteId, ownerId));
    }

    public int softDelete(UUID ownerId, UUID noteId) {
        return tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update(
                "update app.notes set deleted_at = now(), updated_at = now() "
                        + "where id = ? and owner_id = ? and deleted_at is null",
                noteId, ownerId));
    }

    private static Note mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new Note(
                rs.getObject("id", UUID.class),
                rs.getObject("owner_id", UUID.class),
                rs.getString("title"),
                rs.getString("body"),
                rs.getString("body_format"),
                rs.getString("status"),
                rs.getString("source"),
                rs.getObject("term_id", UUID.class),
                rs.getObject("notebook_id", UUID.class),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant(),
                rs.getTimestamp("deleted_at") == null ? null : rs.getTimestamp("deleted_at").toInstant(),
                readMindMap(rs.getString("mind_map")), rs.getObject("personal_context", Boolean.class),
                rs.getBoolean("auto_memory_paused"));
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();

    private static com.fasterxml.jackson.databind.JsonNode readMindMap(String json) {
        if (json == null) return null;
        try {
            return JSON.readTree(json);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("思维导图数据无效", e);
        }
    }
}
