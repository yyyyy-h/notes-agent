package com.notesagent.notes;

import com.notesagent.api.ApiException;
import com.notesagent.tenant.TenantAwareJdbc;
import com.notesagent.tenant.TenantContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** 笔记本：把笔记分层（像 OneNote）。 */
@Service
public class NotebookService {

    private final TenantAwareJdbc tenantJdbc;

    public NotebookService(TenantAwareJdbc tenantJdbc) {
        this.tenantJdbc = tenantJdbc;
    }

    /** 列表带每个笔记本的笔记数（未分类单独返回一条虚拟项）。 */
    public Map<String, Object> list() {
        UUID ownerId = TenantContext.require();
        return tenantJdbc.inTenant(ownerId, jdbc -> {
            List<Map<String, Object>> items = jdbc.query(
                    "select b.id, b.name, b.sort_order, count(n.id) as cnt "
                            + "from app.notebooks b "
                            + "left join app.notes n on n.notebook_id = b.id "
                            + "    and n.owner_id = b.owner_id and n.deleted_at is null and n.source = 'user' "
                            + "where b.owner_id = ? "
                            + "group by b.id, b.name, b.sort_order "
                            + "order by b.sort_order asc, b.created_at asc",
                    (rs, i) -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getObject("id", UUID.class).toString());
                        m.put("name", rs.getString("name"));
                        m.put("noteCount", rs.getInt("cnt"));
                        return m;
                    },
                    ownerId);

            Integer unfiled = jdbc.queryForObject(
                    "select count(*) from app.notes "
                            + "where owner_id = ? and notebook_id is null and deleted_at is null and source = 'user'",
                    Integer.class, ownerId);

            Integer agentCount = jdbc.queryForObject(
                    "select count(*) from app.notes where owner_id = ? and deleted_at is null and source = 'agent'",
                    Integer.class, ownerId);

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("items", items);
            body.put("agentCount", agentCount == null ? 0 : agentCount);
            body.put("unfiledCount", unfiled == null ? 0 : unfiled);
            return body;
        });
    }

    public Map<String, Object> create(String name) {
        UUID ownerId = TenantContext.require();
        String clean = name == null ? "" : name.trim();
        if (clean.isEmpty()) {
            throw new ApiException(400, "NOTEBOOK_NAME_REQUIRED", "笔记本名不能为空");
        }
        if (clean.length() > 60) {
            throw new ApiException(400, "NOTEBOOK_NAME_TOO_LONG", "笔记本名不能超过 60 字");
        }
        UUID id = UUID.randomUUID();
        try {
            tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update(
                    "insert into app.notebooks (id, owner_id, name, sort_order) "
                            + "values (?, ?, ?, coalesce((select max(sort_order) + 1 "
                            + "from app.notebooks where owner_id = ?), 0))",
                    id, ownerId, clean, ownerId));
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new ApiException(409, "NOTEBOOK_NAME_TAKEN", "已经有同名笔记本了：" + clean);
        }
        return Map.of("id", id.toString(), "name", clean, "noteCount", 0);
    }

    public Map<String, Object> rename(UUID id, String name) {
        UUID ownerId = TenantContext.require();
        String clean = name == null ? "" : name.trim();
        if (clean.isEmpty() || clean.length() > 60) {
            throw new ApiException(400, "NOTEBOOK_NAME_INVALID", "笔记本名需为 1–60 字");
        }
        int updated = tenantJdbc.inTenant(ownerId, jdbc -> jdbc.update(
                "update app.notebooks set name = ?, updated_at = now() "
                        + "where id = ? and owner_id = ?",
                clean, id, ownerId));
        if (updated == 0) {
            throw new ApiException(404, "NOTEBOOK_NOT_FOUND", "笔记本不存在");
        }
        return Map.of("id", id.toString(), "name", clean);
    }

    /** 删除笔记本：里面的笔记移到"未分类"，不级联删除。 */
    public void delete(UUID id) {
        UUID ownerId = TenantContext.require();
        tenantJdbc.inTenant(ownerId, jdbc -> {
            Integer exists = jdbc.queryForObject(
                    "select count(*) from app.notebooks where id = ? and owner_id = ?",
                    Integer.class, id, ownerId);
            if (exists == null || exists == 0) {
                throw new ApiException(404, "NOTEBOOK_NOT_FOUND", "笔记本不存在");
            }
            jdbc.update("update app.notes set notebook_id = null "
                    + "where owner_id = ? and notebook_id = ?", ownerId, id);
            jdbc.update("delete from app.notebooks where id = ? and owner_id = ?", id, ownerId);
            return null;
        });
    }
}
