package com.notesagent.notes;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notesagent.api.ApiException;
import com.notesagent.terms.TermNameNormalizer;
import com.notesagent.tenant.TenantAwareJdbc;
import com.notesagent.tenant.TenantContext;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 采用笔记：草稿转正 **并且** 把抽出的概念/关系写进知识图谱。
 *
 * <p>关键约束：
 * <ul>
 *   <li>全部写操作在**同一个租户事务**里（要么全成，要么全不成）；</li>
 *   <li>概念节点建成后**不入队**——入不入队由学习路径决定，不该被笔记绑架；</li>
 *   <li>关系只建在 **knowledge 层**（笔记里的关系是"知识关系"，不是教学计划）；</li>
 *   <li>与已有关系**方向相反**时跳过并报告冲突，绝不覆盖。</li>
 * </ul>
 */
@Service
public class NoteAdoptService {

    private static final Logger log = LoggerFactory.getLogger(NoteAdoptService.class);

    private static final Set<String> EDGE_TYPES = Set.of(
            "prerequisite", "part_of", "derived_from", "used_for",
            "contrast", "causes", "instance_of", "equivalent_to");

    private final TenantAwareJdbc tenantJdbc;
    private final ObjectMapper mapper = new ObjectMapper();

    public NoteAdoptService(TenantAwareJdbc tenantJdbc) {
        this.tenantJdbc = tenantJdbc;
    }

    public Map<String, Object> adopt(UUID noteId) {
        UUID ownerId = TenantContext.require();
        return tenantJdbc.inTenant(ownerId, jdbc -> {
            List<Map<String, Object>> rows = jdbc.query(
                    "select status, extraction::text as extraction, provenance->>'notebookName' as notebook_name "
                            + "from app.notes where id = ? and owner_id = ? and deleted_at is null for update",
                    (rs, i) -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("status", rs.getString("status"));
                        m.put("extraction", rs.getString("extraction"));
                        m.put("notebookName", rs.getString("notebook_name"));
                        return m;
                    },
                    noteId, ownerId);
            if (rows.isEmpty()) {
                throw new ApiException(404, "NOTE_NOT_FOUND", "笔记不存在");
            }
            String status = (String) rows.get(0).get("status");
            if ("active".equals(status)) {
                return Map.of("noteId", noteId.toString(), "status", "active", "alreadyAdopted", true);
            }
            String requestedNotebook = (String) rows.getFirst().get("notebookName");
            NotebookTarget target = requestedNotebook == null ? null : resolveNotebook(jdbc, ownerId, requestedNotebook);

            JsonNode extraction;
            try {
                String raw = (String) rows.get(0).get("extraction");
                extraction = raw == null ? mapper.createObjectNode() : mapper.readTree(raw);
            } catch (Exception e) {
                extraction = mapper.createObjectNode();
            }

            // 1) 概念：找不到就建（status=unknown，不入队）
            Map<String, UUID> ids = new LinkedHashMap<>();
            int createdTerms = 0;
            for (JsonNode c : extraction.path("concepts")) {
                String name = c.path("name").asText("").trim();
                if (name.isEmpty()) {
                    continue;
                }
                String key = TermNameNormalizer.key(name);
                List<UUID> found = jdbc.query(
                        "select term_id from app.term_names where owner_id = ? and name_key = ?",
                        (rs, i) -> rs.getObject("term_id", UUID.class), ownerId, key);
                if (!found.isEmpty()) {
                    ids.put(key, found.get(0));
                    continue;
                }
                UUID termId = UUID.randomUUID();
                jdbc.update("insert into app.terms (id, owner_id) values (?, ?)", termId, ownerId);
                jdbc.update("insert into app.term_names "
                                + "(id, owner_id, term_id, name_key, display, kind, normalizer_version) "
                                + "values (?, ?, ?, ?, ?, 'canonical', ?)",
                        UUID.randomUUID(), ownerId, termId, key, name,
                        TermNameNormalizer.VERSION);
                ids.put(key, termId);
                createdTerms++;
            }

            // 2) 关系：白名单 + 去重 + 冲突跳过
            int createdEdges = 0;
            List<String> conflicts = new ArrayList<>();
            for (JsonNode r : extraction.path("relations")) {
                String type = r.path("type").asText("");
                String fromName = r.path("from").asText("").trim();
                String toName = r.path("to").asText("").trim();
                UUID from = ids.get(TermNameNormalizer.key(fromName));
                UUID to = ids.get(TermNameNormalizer.key(toName));
                if (from == null || to == null || from.equals(to) || !EDGE_TYPES.contains(type)) {
                    continue;
                }
                if (exists(jdbc, ownerId, type, from, to)) {
                    continue;
                }
                if (exists(jdbc, ownerId, type, to, from)) {
                    conflicts.add(fromName + " -[" + type + "]-> " + toName
                            + "（已有反向关系，已跳过）");
                    continue;
                }
                jdbc.update("insert into app.edges "
                                + "(id, owner_id, layer, type_code, from_term_id, to_term_id, created_by) "
                                + "values (?, ?, 'knowledge', ?, ?, ?, 'agent')",
                        UUID.randomUUID(), ownerId, type, from, to);
                createdEdges++;
            }

            // 3) 草稿转正
            jdbc.update("update app.notes set status = 'active', updated_at = now(), extraction = null, "
                    + "notebook_id = coalesce(?, notebook_id) where id = ? and owner_id = ?",
                    target == null ? null : target.id(), noteId, ownerId);

            log.info("采用笔记 {}：新建术语 {}，新建关系 {}，冲突 {}", noteId, createdTerms, createdEdges,
                    conflicts.size());
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("noteId", noteId.toString());
            if (target != null) body.put("notebookName", target.name());
            body.put("status", "active");
            body.put("createdTerms", createdTerms);
            body.put("createdEdges", createdEdges);
            body.put("conflicts", conflicts);
            return body;
        });
    }

    private record NotebookTarget(UUID id, String name) {}

    private NotebookTarget resolveNotebook(org.springframework.jdbc.core.JdbcTemplate jdbc, UUID owner, String name) {
        String alternate = name.endsWith("笔记本") ? name.substring(0, name.length() - 3).strip() : name + "笔记本";
        return jdbc.query("""
                select id, name from app.notebooks where owner_id = ? and name in (?, ?)
                order by (name = ?) desc limit 1 for key share
                """, (row, index) -> new NotebookTarget(row.getObject("id", UUID.class), row.getString("name")),
                owner, name, alternate, name).stream().findFirst()
                .orElseThrow(() -> ApiException.conflict("NOTE_DESTINATION_NOT_FOUND",
                        "找不到笔记本「" + name + "」。创建或恢复该笔记本后，可再次采用这份草稿。"));
    }

    private boolean exists(org.springframework.jdbc.core.JdbcTemplate jdbc, UUID ownerId,
                           String type, UUID from, UUID to) {
        Boolean exists = jdbc.queryForObject(
                "select exists(select 1 from app.edges where owner_id = ? and layer = 'knowledge' "
                        + "and type_code = ? and from_term_id = ? and to_term_id = ? and status = 'active')",
                Boolean.class, ownerId, type, from, to);
        return Boolean.TRUE.equals(exists);
    }
}
