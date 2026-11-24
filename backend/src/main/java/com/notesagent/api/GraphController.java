package com.notesagent.api;

import com.notesagent.graph.GraphService;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 知识图谱（只读视图）。 */
@RestController
@RequestMapping("/api/graph")
public class GraphController {

    private final GraphService graph;

    public GraphController(GraphService graph) {
        this.graph = graph;
    }

    @GetMapping
    public Map<String, Object> graph() {
        return graph.graph();
    }
}
