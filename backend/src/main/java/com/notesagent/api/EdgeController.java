package com.notesagent.api;

import com.notesagent.terms.EdgeService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 边接口（切片 2 只开放计划层）。 */
@RestController
@RequestMapping("/api/edges/plan")
public class EdgeController {

    public record CreateEdgeRequest(
            @NotNull UUID fromTermId,
            @NotNull UUID toTermId,
            @NotBlank String type) {
    }

    private final EdgeService edges;

    public EdgeController(EdgeService edges) {
        this.edges = edges;
    }

    @PostMapping
    public Map<String, Object> create(@Valid @RequestBody CreateEdgeRequest request) {
        return edges.createPlanEdge(request.fromTermId(), request.toTermId(), request.type());
    }

    @GetMapping
    public Map<String, Object> list() {
        List<Map<String, Object>> items = edges.listPlanEdges();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", items);
        body.put("total", items.size());
        return body;
    }
}
