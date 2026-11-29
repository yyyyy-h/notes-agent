package com.notesagent.goal;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.UUID;

/**
 * 路径规划端口（M4 / Python agent 服务）。
 *
 * <p>它只产出**提案**：节点、边、顺序都还没落库，必须经用户点头 + 内核校验才生效。
 */
public interface PlanPort {

    record TermRef(String name, String status) {
    }

    record EdgeRef(String from, String to, String type) {
    }

    record Node(String name, String status, String why, String focus, String nextUse) {
        public Node(String name, String status, String why) {
            this(name, status, why, null, null);
        }
    }

    record Edge(String from, String to, String type, String why) {
    }

    record Plan(String goal, List<Node> nodes, List<Edge> edges, List<String> order,
                String rationale) {
    }

    Plan propose(UUID ownerId, String goal, List<TermRef> existingTerms, List<EdgeRef> existingEdges);

    default Plan propose(UUID ownerId, String goal, List<TermRef> existingTerms,
                         List<EdgeRef> existingEdges, List<com.notesagent.retrieval.Material> materials) {
        return propose(ownerId, goal, existingTerms, existingEdges);
    }

    default Plan propose(UUID ownerId, String goal, List<TermRef> existingTerms, List<EdgeRef> existingEdges,
                         List<com.notesagent.retrieval.Material> materials, JsonNode learningIntent) {
        return propose(ownerId, goal, existingTerms, existingEdges, materials);
    }
}
