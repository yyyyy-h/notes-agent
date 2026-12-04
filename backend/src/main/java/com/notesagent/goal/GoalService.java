package com.notesagent.goal;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notesagent.api.ApiException;
import com.notesagent.chat.ConversationRepository;
import com.notesagent.terms.EdgeRepository;
import com.notesagent.terms.Term;
import com.notesagent.terms.TermIntakeService;
import com.notesagent.terms.TermNameNormalizer;
import com.notesagent.terms.TermRepository;
import com.notesagent.tenant.TenantContext;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * 目标分解（Goal Decomposition）——本产品的核心体验。
 *
 * <p>两步走，**中间必须经过用户点头**：
 * <ol>
 *   <li>{@link #propose}：Agent 提议路径，<b>不落库</b>，只返回给前端展示；</li>
 *   <li>{@link #apply}：用户确认后，内核**重新校验**再建节点、建边、入队。</li>
 * </ol>
 *
 * <p>为什么 apply 要重新校验：提议是外部输入（模型产出），不能信任；
 * 只有内核的校验才是有效的。
 */
@Service
public class GoalService {

    private static final Set<String> ALLOWED_EDGE_TYPES =
            Set.of("prerequisite", "part_of", "derived_from");
    private static final int MAX_NODES = 6;
    private static final int MAX_EDGES = 10;

    private final PlanPort planPort;
    private final TermRepository terms;
    private final EdgeRepository edges;
    private final TermIntakeService intake;
    private final com.notesagent.retrieval.MaterialService materials;
    private final ConversationRepository conversations;
    private final ObjectMapper mapper;

    public GoalService(PlanPort planPort, TermRepository terms, EdgeRepository edges,
                       TermIntakeService intake, com.notesagent.retrieval.MaterialService materials,
                       ConversationRepository conversations, ObjectMapper mapper) {
        this.planPort = planPort;
        this.terms = terms;
        this.edges = edges;
        this.intake = intake;
        this.materials = materials;
        this.conversations = conversations;
        this.mapper = mapper;
    }

    /** 提议一条学习路径（不落库）。goalText 可以是自然语言，规范名由模型给出。 */
    public PlanPort.Plan propose(String goalText, UUID conversationId, UUID studyHandoffId) {
        return proposeForOwner(TenantContext.require(), goalText, conversationId, studyHandoffId);
    }

    public PlanPort.Plan proposeForOwner(UUID ownerId, String goalText, UUID conversationId, UUID studyHandoffId) {
        String raw = goalText == null ? "" : goalText.trim();
        if (raw.isEmpty() || raw.length() > 200) {
            throw new ApiException(400, "GOAL_REQUIRED", "请给出 200 字以内的学习目标");
        }
        JsonNode learningIntent = null;
        if (studyHandoffId != null) {
            var handoff = conversations.studyHandoff(ownerId, conversationId, studyHandoffId)
                    .filter(saved -> saved.goal().equals(raw))
                    .orElseThrow(() -> ApiException.badRequest("STUDY_HANDOFF_INVALID", "学习目标与对话交接记录不匹配。"));
            try {
                learningIntent = mapper.readTree(handoff.intentJson());
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("学习交接记录无法读取", e);
            }
        }

        List<PlanPort.TermRef> existing = new ArrayList<>();
        for (Term t : terms.list(ownerId, 200)) {
            String display = t.names().stream()
                    .filter(Term.Name::canonical)
                    .map(Term.Name::display)
                    .findFirst()
                    .orElse(null);
            if (display != null) {
                existing.add(new PlanPort.TermRef(display, t.status()));
            }
        }

        List<PlanPort.EdgeRef> existingEdges = new ArrayList<>();
        for (EdgeRepository.EdgeRow row : edges.listActiveByLayer(ownerId, "plan")) {
            String from = displayOf(ownerId, row.from());
            String to = displayOf(ownerId, row.to());
            if (from != null && to != null) {
                existingEdges.add(new PlanPort.EdgeRef(from, to, row.typeCode()));
            }
        }

        var references = materials.fromConversation(ownerId, conversationId);
        PlanPort.Plan plan = planPort.propose(ownerId, raw, existing, existingEdges, references, learningIntent);
        try {
            var checked = dropMasteredPrerequisites(plan, ownerId);
            validate(checked);
            return checked.withExecution(plan.toolTrace(), plan.usage());
        } catch (ApiException rejected) {
            if (plan.baseline() == null) throw rejected;
            var checked = dropMasteredPrerequisites(plan.baseline(), ownerId);
            validate(checked);
            var trace = plan.toolTrace();
            if (trace instanceof com.fasterxml.jackson.databind.node.ObjectNode object) {
                trace = object.deepCopy().put("used", false);
            }
            return checked.withExecution(trace, plan.usage());
        }
    }

    public static Map<String, Object> proposalPayload(String goal, UUID handoff, PlanPort.Plan plan) {
        var payload = new LinkedHashMap<String, Object>(Map.of(
                "goal", plan.goal() == null ? "" : plan.goal(),
                "nodes", plan.nodes().stream().map(n -> Map.of("name", n.name(), "status", n.status(),
                        "why", n.why() == null ? "" : n.why(), "focus", n.focus() == null ? "" : n.focus(),
                        "nextUse", n.nextUse() == null ? "" : n.nextUse())).toList(),
                "edges", plan.edges() == null ? List.of() : plan.edges().stream()
                        .map(e -> Map.of("from", e.from(), "to", e.to(), "type", e.type(),
                                "why", e.why() == null ? "" : e.why())).toList(),
                "order", plan.order() == null ? List.of() : plan.order(),
                "rationale", plan.rationale() == null ? "" : plan.rationale()));
        if (handoff != null) payload.put("studyHandoffId", handoff);
        if (plan.toolTrace() != null) payload.put("toolTrace", plan.toolTrace());
        var result = new LinkedHashMap<String, Object>(Map.of("goal", goal, "plan", payload));
        if (plan.usage() != null && plan.usage().isArray()) result.put("usage", plan.usage());
        return result;
    }

    /**
     * 用户点头后落库：建节点、建计划边、自动入队。
     *
     * <p>**重新校验**：不信任前端回传的提案。
     */
    public Map<String, Object> apply(String goalText, PlanPort.Plan plan) {
        UUID ownerId = TenantContext.require();
        // 规范目标以模型给出的 goal 为准；原话只用于兜底
        String goal = plan.goal() == null || plan.goal().isBlank()
                ? (goalText == null ? "" : goalText.trim())
                : plan.goal().trim();

        List<PlanPort.TermRef> existing = new ArrayList<>();
        for (Term t : terms.list(ownerId, 200)) {
            t.names().stream().filter(Term.Name::canonical).findFirst()
                    .ifPresent(n -> existing.add(new PlanPort.TermRef(n.display(), t.status())));
        }
        plan = dropMasteredPrerequisites(plan, ownerId);
        validate(plan);

        Map<String, UUID> ids = new LinkedHashMap<>();
        int created = 0;
        for (PlanPort.Node node : plan.nodes()) {
            String key = TermNameNormalizer.key(node.name());
            UUID existingId = terms.findTermIdByNameKey(ownerId, key).orElse(null);
            if (existingId != null) {
                ids.put(key, existingId);
                // 已存在但未入队 → 补入队（自动，不需要用户点）
                String status = terms.findStatus(ownerId, existingId).orElse("unknown");
                if ("unknown".equals(status)) {
                    intake.introduce(node.name(), null);
                }
            } else {
                ids.put(key, intake.introduce(node.name(), null));
                created++;
            }
        }

        int createdEdges = 0;
        for (PlanPort.Edge edge : plan.edges()) {
            UUID fromId = ids.get(TermNameNormalizer.key(edge.from()));
            UUID toId = ids.get(TermNameNormalizer.key(edge.to()));
            if (fromId == null || toId == null) {
                continue;
            }
            if (!edges.existsActive(ownerId, "plan", edge.type(), fromId, toId)) {
                edges.insertByAgent(UUID.randomUUID(), ownerId, "plan", edge.type(), fromId, toId);
                createdEdges++;
            }
        }

        return Map.of(
                "goal", goal,
                "goalTermId", ids.getOrDefault(TermNameNormalizer.key(goal), UUID.fromString(
                        "00000000-0000-0000-0000-000000000000")).toString(),
                "createdNodes", created,
                "createdEdges", createdEdges,
                "order", plan.order(),
                "nodes", ids.entrySet().stream()
                        .map(e -> Map.of("nameKey", e.getKey(), "id", e.getValue().toString()))
                        .toList());
    }

    /**
     * 去掉"已经掌握（或本来就会）"的前置节点。
     *
     * <p>模型偶尔仍会把已掌握的概念列成前置（提示词只是软约束）。
     * 这里用内核的确定性事实过滤：**已掌握的不再教**。
     * 目标是必须保留的（否则路径没意义）。
     */
    private PlanPort.Plan dropMasteredPrerequisites(PlanPort.Plan plan, UUID ownerId) {
        if (plan == null || plan.nodes() == null) {
            return plan;
        }
        String goalKey = TermNameNormalizer.key(plan.goal() == null ? "" : plan.goal());

        java.util.Map<String, String> statusByKey = new java.util.HashMap<>();
        for (Term t : terms.list(ownerId, 500)) {
            String display = t.names().stream().filter(Term.Name::canonical)
                    .map(Term.Name::display).findFirst().orElse(null);
            if (display != null) {
                statusByKey.put(TermNameNormalizer.key(display), t.status());
            }
        }

        java.util.Set<String> drop = new java.util.HashSet<>();
        for (PlanPort.Node node : plan.nodes()) {
            String key = TermNameNormalizer.key(node.name());
            if (key.equals(goalKey)) {
                continue;
            }
            String status = statusByKey.get(key);
            if ("confirmed".equals(status) || "declared_known".equals(status)) {
                drop.add(key);
            }
        }
        if (drop.isEmpty()) {
            return plan;
        }

        List<PlanPort.Node> nodes = plan.nodes().stream()
                .filter(n -> !drop.contains(TermNameNormalizer.key(n.name())))
                .toList();
        List<PlanPort.Edge> edges = (plan.edges() == null ? List.<PlanPort.Edge>of() : plan.edges())
                .stream()
                .filter(e -> !drop.contains(TermNameNormalizer.key(e.from()))
                        && !drop.contains(TermNameNormalizer.key(e.to())))
                .toList();
        List<String> order = (plan.order() == null ? List.<String>of() : plan.order()).stream()
                .filter(n -> !drop.contains(TermNameNormalizer.key(n)))
                .toList();

        return new PlanPort.Plan(plan.goal(), nodes, edges, order, plan.rationale());
    }

    // ---------- 校验 ----------

    private void validate(PlanPort.Plan plan) {
        if (plan == null || plan.nodes() == null || plan.nodes().isEmpty()) {
            throw new ApiException(422, "PLAN_EMPTY", "规划结果为空");
        }
        if (plan.nodes().size() > MAX_NODES) {
            throw new ApiException(422, "PLAN_TOO_LARGE",
                    "路径节点超过上限 " + MAX_NODES + "（实际 " + plan.nodes().size() + "）");
        }
        if (plan.edges() != null && plan.edges().size() > MAX_EDGES) {
            throw new ApiException(422, "PLAN_TOO_LARGE", "路径边超过上限 " + MAX_EDGES);
        }

        Set<String> names = new HashSet<>();
        for (PlanPort.Node node : plan.nodes()) {
            String key = TermNameNormalizer.key(node.name());
            if (key.isEmpty()) {
                throw new ApiException(422, "PLAN_INVALID_NODE", "节点名不能为空");
            }
            if (!names.add(key)) {
                throw new ApiException(422, "PLAN_DUPLICATE_NODE", "节点重复：" + node.name());
            }
        }
        String goalKey = TermNameNormalizer.key(plan.goal() == null ? "" : plan.goal());
        if (goalKey.isEmpty() || !names.contains(goalKey)) {
            throw new ApiException(422, "PLAN_MISSING_GOAL",
                    "路径里必须包含目标节点「" + (plan.goal() == null ? "" : plan.goal()) + "」");
        }

        Map<String, Set<String>> adjacency = new HashMap<>();
        for (PlanPort.Edge edge : plan.edges() == null ? List.<PlanPort.Edge>of() : plan.edges()) {
            if (!ALLOWED_EDGE_TYPES.contains(edge.type())) {
                throw new ApiException(422, "PLAN_BAD_EDGE_TYPE",
                        "计划层不允许的边类型：" + edge.type());
            }
            String fromKey = TermNameNormalizer.key(edge.from());
            String toKey = TermNameNormalizer.key(edge.to());
            if (fromKey.equals(toKey)) {
                throw new ApiException(422, "PLAN_SELF_LOOP", "出现自环：" + edge.from());
            }
            if (!names.contains(fromKey) || !names.contains(toKey)) {
                throw new ApiException(422, "PLAN_DANGLING_EDGE",
                        "边的端点不在路径节点里：" + edge.from() + " -> " + edge.to());
            }
            adjacency.computeIfAbsent(toKey, k -> new HashSet<>()).add(fromKey);
        }

        // 环检测（DFS）
        Set<String> visiting = new HashSet<>();
        Set<String> done = new HashSet<>();
        for (String node : names) {
            if (hasCycle(node, adjacency, visiting, done)) {
                throw new ApiException(422, "PLAN_CYCLE", "路径里存在环，无法排序");
            }
        }

        // order 必须是拓扑序且覆盖所有节点
        List<String> order = plan.order() == null ? List.of() : plan.order();
        if (order.size() != names.size()) {
            throw new ApiException(422, "PLAN_BAD_ORDER", "顺序必须覆盖全部节点");
        }
        Set<String> seen = new HashSet<>();
        for (String name : order) {
            String key = TermNameNormalizer.key(name);
            if (!names.contains(key)) {
                throw new ApiException(422, "PLAN_BAD_ORDER", "顺序里出现未知节点：" + name);
            }
            Set<String> deps = adjacency.getOrDefault(key, Set.of());
            if (!seen.containsAll(deps)) {
                throw new ApiException(422, "PLAN_BAD_ORDER",
                        "顺序不合法：" + name + " 的前置还没排到前面");
            }
            seen.add(key);
        }
    }

    private boolean hasCycle(String node, Map<String, Set<String>> adjacency,
                             Set<String> visiting, Set<String> done) {
        if (done.contains(node)) {
            return false;
        }
        if (!visiting.add(node)) {
            return true;
        }
        for (String next : adjacency.getOrDefault(node, Set.of())) {
            if (hasCycle(next, adjacency, visiting, done)) {
                return true;
            }
        }
        visiting.remove(node);
        done.add(node);
        return false;
    }

    private String displayOf(UUID ownerId, UUID termId) {
        return terms.findById(ownerId, termId)
                .flatMap(t -> t.names().stream().filter(Term.Name::canonical)
                        .map(Term.Name::display).findFirst())
                .orElse(null);
    }
}
