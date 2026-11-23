package com.notesagent.terms;

import com.notesagent.api.ApiException;
import com.notesagent.tenant.TenantContext;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * 边服务（切片 2 只开放**计划层**）。
 *
 * <p>为什么计划层可以开放、知识层不行：知识边要求两端已确认，而确认流程在切片 3。
 * 现在建一条"两端未确认的知识边"无法被验证，属于假完成。
 *
 * <p>环检测：插入 `from → to` 前，检查是否已存在 `to ⇝ from` 的路径。
 * 存在则说明成环，拒绝（规则 4 要求依赖关系是有向无环的）。
 */
@Service
public class EdgeService {

    public static final String LAYER_PLAN = "plan";

    private final EdgeRepository edges;
    private final TermRepository terms;

    public EdgeService(EdgeRepository edges, TermRepository terms) {
        this.edges = edges;
        this.terms = terms;
    }

    public Map<String, Object> createPlanEdge(UUID fromTermId, UUID toTermId, String typeCode) {
        UUID ownerId = TenantContext.require();

        if (fromTermId.equals(toTermId)) {
            throw new ApiException(400, "EDGE_SELF_LOOP", "不允许自环");
        }
        String display = edges.findPlanTypeDisplay(ownerId, typeCode)
                .orElseThrow(() -> new ApiException(400, "EDGE_TYPE_INVALID",
                        "边类型不支持计划层: " + typeCode));

        // 两端必须存在（且属于自己——RLS + owner 条件共同保证）
        terms.findById(ownerId, fromTermId)
                .orElseThrow(() -> new ApiException(404, "TERM_NOT_FOUND", "起点术语不存在"));
        terms.findById(ownerId, toTermId)
                .orElseThrow(() -> new ApiException(404, "TERM_NOT_FOUND", "终点术语不存在"));

        if (edges.existsActive(ownerId, LAYER_PLAN, typeCode, fromTermId, toTermId)) {
            throw new ApiException(409, "EDGE_DUPLICATE", "同样的边已存在");
        }
        if (wouldCreateCycle(ownerId, fromTermId, toTermId)) {
            throw new ApiException(400, "EDGE_CYCLE",
                    "这条边会形成环：" + fromTermId + " → " + toTermId);
        }

        UUID id = UUID.randomUUID();
        edges.insert(id, ownerId, LAYER_PLAN, typeCode, fromTermId, toTermId, "user");

        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("id", id.toString());
        body.put("layer", LAYER_PLAN);
        body.put("type", typeCode);
        body.put("typeDisplay", display);
        body.put("from", fromTermId.toString());
        body.put("to", toTermId.toString());
        return body;
    }

    public List<Map<String, Object>> listPlanEdges() {
        UUID ownerId = TenantContext.require();
        List<Map<String, Object>> out = new ArrayList<>();
        for (EdgeRepository.EdgeRow e : edges.listActiveByLayer(ownerId, LAYER_PLAN)) {
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("id", e.id().toString());
            m.put("type", e.typeCode());
            m.put("from", e.from().toString());
            m.put("to", e.to().toString());
            out.add(m);
        }
        return out;
    }

    /** 若已存在 to ⇝ from 的路径，则新增 from → to 会成环。 */
    boolean wouldCreateCycle(UUID ownerId, UUID from, UUID to) {
        Map<UUID, List<UUID>> adjacency = new HashMap<>();
        for (EdgeRepository.EdgeRow e : edges.listActiveByLayer(ownerId, LAYER_PLAN)) {
            adjacency.computeIfAbsent(e.from(), k -> new ArrayList<>()).add(e.to());
        }
        return reachable(adjacency, to, from, new HashSet<>());
    }

    private static boolean reachable(Map<UUID, List<UUID>> adjacency, UUID start, UUID target,
                                     Set<UUID> visited) {
        ArrayDeque<UUID> queue = new ArrayDeque<>();
        queue.add(start);
        while (!queue.isEmpty()) {
            UUID node = queue.poll();
            if (node.equals(target)) {
                return true;
            }
            if (!visited.add(node)) {
                continue;
            }
            for (UUID next : Optional.ofNullable(adjacency.get(node)).orElse(List.of())) {
                queue.add(next);
            }
        }
        return false;
    }
}
