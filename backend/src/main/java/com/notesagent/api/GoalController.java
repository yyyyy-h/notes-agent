package com.notesagent.api;

import com.notesagent.goal.GoalService;
import com.notesagent.goal.PlanPort;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 目标分解接口。
 *
 * <p>两步：先 `propose` 看路径（不落库），你点头后 `apply` 才建节点/边/入队。
 */
@RestController
@RequestMapping("/api/goals")
public class GoalController {

    public record ProposeRequest(@NotBlank @Size(max = 200) String goal, UUID conversationId, UUID studyHandoffId) {
    }

    public record PlanBody(
            String goal,
            List<NodeBody> nodes,
            List<EdgeBody> edges,
            List<String> order,
            String rationale,
            UUID studyHandoffId) {
    }

    public record NodeBody(String name, String status, String why, String focus, String nextUse) {
    }

    public record EdgeBody(String from, String to, String type, String why) {
    }

    public record ApplyRequest(@NotBlank @Size(max = 200) String goal, PlanBody plan) {
    }

    private final GoalService goals;

    public GoalController(GoalService goals) {
        this.goals = goals;
    }

    @PostMapping("/propose")
    public Map<String, Object> propose(@jakarta.validation.Valid @RequestBody ProposeRequest request) {
        PlanPort.Plan plan = goals.propose(request.goal(), request.conversationId(), request.studyHandoffId());
        var payload = new java.util.LinkedHashMap<>(toJson(plan));
        if (request.studyHandoffId() != null) payload.put("studyHandoffId", request.studyHandoffId());
        if (plan.toolTrace() != null) payload.put("toolTrace", plan.toolTrace());
        var result = new java.util.LinkedHashMap<String, Object>(Map.of("goal", request.goal(), "plan", payload));
        if (plan.usage() != null && plan.usage().isArray()) result.put("usage", plan.usage());
        return result;
    }

    @PostMapping("/apply")
    public Map<String, Object> apply(@jakarta.validation.Valid @RequestBody ApplyRequest request) {
        PlanBody body = request.plan();
        PlanPort.Plan plan = new PlanPort.Plan(
                body.goal() == null || body.goal().isBlank() ? request.goal() : body.goal(),
                body.nodes() == null ? List.of() : body.nodes().stream()
                        .map(n -> new PlanPort.Node(n.name(), n.status() == null ? "unknown" : n.status(),
                                n.why(), n.focus(), n.nextUse()))
                        .toList(),
                body.edges() == null ? List.of() : body.edges().stream()
                        .map(e -> new PlanPort.Edge(e.from(), e.to(), e.type(), e.why()))
                        .toList(),
                body.order() == null ? List.of() : body.order(),
                body.rationale());
        return goals.apply(request.goal(), plan);
    }

    private Map<String, Object> toJson(PlanPort.Plan plan) {
        return Map.of(
                "goal", plan.goal() == null ? "" : plan.goal(),
                "nodes", plan.nodes().stream()
                        .map(n -> Map.of("name", n.name(), "status", n.status(),
                                "why", n.why() == null ? "" : n.why(),
                                "focus", n.focus() == null ? "" : n.focus(),
                                "nextUse", n.nextUse() == null ? "" : n.nextUse()))
                        .toList(),
                "edges", plan.edges() == null ? List.of() : plan.edges().stream()
                        .map(e -> Map.of("from", e.from(), "to", e.to(), "type", e.type(),
                                "why", e.why() == null ? "" : e.why()))
                        .toList(),
                "order", plan.order() == null ? List.of() : plan.order(),
                "rationale", plan.rationale() == null ? "" : plan.rationale());
    }
}
