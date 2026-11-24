package com.notesagent.graph;

import com.notesagent.embedding.EmbeddingService;
import com.notesagent.embedding.TermEmbeddingRepository;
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
    private final TermEmbeddingRepository embeddings;

    private final EmbeddingService embeddingService;

    public GraphService(TermRepository terms, EdgeRepository edges,
                        TermEmbeddingRepository embeddings, EmbeddingService embeddingService) {
        this.terms = terms;
        this.edges = edges;
        this.embeddings = embeddings;
        this.embeddingService = embeddingService;
    }

    public Map<String, Object> graph() {
        UUID ownerId = TenantContext.require();

        Map<UUID, String> display = new LinkedHashMap<>();
        List<Map<String, Object>> nodes = new ArrayList<>();
        Map<UUID, String> statusById = new LinkedHashMap<>();
        for (Term t : terms.list(ownerId, 500)) {
            String name = t.names().stream().filter(Term.Name::canonical)
                    .map(Term.Name::display).findFirst().orElse(null);
            if (name == null) {
                continue;
            }
            display.put(t.id(), name);
            statusById.put(t.id(), t.status());
            Map<String, Object> n = new LinkedHashMap<>();
            n.put("id", t.id().toString());
            n.put("name", name);
            n.put("status", t.status());
            nodes.add(n);
        }

        // 语义布局：有向量的节点按 PCA 投到二维，让相似的挨在一起
        applySemanticLayout(ownerId, nodes);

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
        body.put("layout", "semantic");
        body.put("canvas", Map.of(
                "width", SemanticLayout.CANVAS_W,
                "height", SemanticLayout.CANVAS_H,
                "nodeWidth", SemanticLayout.NODE_W,
                "nodeHeight", SemanticLayout.NODE_H));
        return body;
    }

    /**
     * 把向量投影到画布坐标，写进 node 的 x/y。
     *
     * <p>没有向量的节点（新词还没来得及回填）不给坐标，前端会把它们放在底部一排。
     */
    private void applySemanticLayout(UUID ownerId, List<Map<String, Object>> nodes) {
        // 先把还没有向量的节点批量补上（一次调用），否则它们画不出语义位置
        embeddingService.ensureBatch(ownerId, 200);
        Map<UUID, float[]> vectors = embeddings.allVectors(ownerId);
        if (vectors.size() < 3) {
            return; // 点太少，PCA 没有意义
        }
        // SemanticLayout 已经做好投影、防重叠和边界夹紧，直接给画布坐标
        List<SemanticLayout.Point> points = SemanticLayout.project(vectors);
        if (points.isEmpty()) {
            return;
        }
        Map<String, double[]> byId = new LinkedHashMap<>();
        for (SemanticLayout.Point p : points) {
            byId.put(p.termId().toString(), new double[]{p.x(), p.y()});
        }
        for (Map<String, Object> node : nodes) {
            double[] pos = byId.get((String) node.get("id"));
            if (pos != null) {
                node.put("x", Math.round(pos[0] * 10) / 10.0);
                node.put("y", Math.round(pos[1] * 10) / 10.0);
            }
        }
    }
}
