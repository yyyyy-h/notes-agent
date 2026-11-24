package com.notesagent.graph;

import com.notesagent.terms.EdgeRepository;
import com.notesagent.terms.Term;
import com.notesagent.terms.TermRepository;
import com.notesagent.tenant.TenantContext;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * 知识图谱视图（只读）。
 *
 * <p>给前端画图用：节点 = 术语（带状态），边 = 计划层/知识层关系（带类型）。
 * **不做任何写操作**——图谱的真相仍在 terms / edges 里。
 */
@Service
public class GraphService {

    private final TermRepository terms;
    private final EdgeRepository edges;

    public GraphService(TermRepository terms, EdgeRepository edges) {
        this.terms = terms;
        this.edges = edges;
    }

    public Map<String, Object> graph() {
        UUID ownerId = TenantContext.require();

        Map<UUID, String> display = new LinkedHashMap<>();
        List<Map<String, Object>> nodes = new ArrayList<>();
        for (Term t : terms.list(ownerId, 500)) {
            String name = t.names().stream().filter(Term.Name::canonical)
                    .map(Term.Name::display).findFirst().orElse(null);
            if (name == null) {
                continue;
            }
            display.put(t.id(), name);
            Map<String, Object> n = new LinkedHashMap<>();
            n.put("id", t.id().toString());
            n.put("name", name);
            n.put("status", t.status());
            nodes.add(n);
        }

        List<Map<String, Object>> edgesOut = new ArrayList<>();
        for (String layer : List.of("plan", "knowledge")) {
            for (EdgeRepository.EdgeRow row : edges.listActiveByLayer(ownerId, layer)) {
                String from = display.get(row.from());
                String to = display.get(row.to());
                if (from == null || to == null || from.equals(to)) {
                    continue;
                }
                Map<String, Object> e = new LinkedHashMap<>();
                e.put("from", from);
                e.put("to", to);
                e.put("type", row.typeCode());
                e.put("layer", layer);
                edgesOut.add(e);
            }
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("nodes", nodes);
        body.put("edges", edgesOut);
        return body;
    }
}
