package com.notesagent.study.teach;

import com.notesagent.study.LearningPreferences;

import com.fasterxml.jackson.databind.JsonNode;
import com.notesagent.api.ApiException;
import com.notesagent.goal.PlanPort;
import com.notesagent.retrieval.Material;
import com.notesagent.study.TeachingTask;
import com.notesagent.study.FormalNodeMemory;
import com.notesagent.terms.Term;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** Python 节点 Agent 生成首讲提案，正式校验和提交由 TeachService 负责。 */
@Component
@ConditionalOnProperty(name = "agent.enabled", havingValue = "true")
public class HttpTeachingClient {
    private final LearningPreferences.Store preferences;
    private final RestClient client;

    public HttpTeachingClient(LearningPreferences.Store preferences, @Value("${agent.base-url:http://127.0.0.1:8001}") String baseUrl,
                              @Value("${agent.timeout-seconds:60}") int timeoutSeconds) {
        this.preferences = preferences;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(timeoutSeconds));
        client = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }

    public ExplanationProposer.Proposal propose(Term term, String name, int remaining, String feedback,
                                                List<Material> materials, TeachingTask task, List<PlanPort.TermRef> anchors,
                                                List<String> forbiddenTerms) {
        return propose(term, name, remaining, feedback, materials, task, anchors, forbiddenTerms, null);
    }

    public ExplanationProposer.Proposal propose(Term term, String name, int remaining, String feedback,
                                                List<Material> materials, TeachingTask task, List<PlanPort.TermRef> anchors,
                                                List<String> forbiddenTerms, FormalNodeMemory.Understanding understanding) {
        Map<String, Object> termFact = new LinkedHashMap<>();
        termFact.put("name", name);
        if (term.definition() != null && !term.definition().isBlank()) termFact.put("definition", term.definition());
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("term", termFact);
        preferences.addTo(term.ownerId(), facts);
        if (!anchors.isEmpty()) facts.put("anchors", anchors);
        if (task != null) facts.put("teaching_task", task);
        if (understanding != null) facts.put("node_understanding", understanding);
        if (feedback != null) facts.put("revision_feedback",
                feedback.substring(0, feedback.offsetByCodePoints(0, Math.min(2000, feedback.codePointCount(0, feedback.length())))));
        if (!materials.isEmpty()) {
            facts.put("materials", materials.stream().map(m -> Map.of(
                    "source", m.source(), "text", m.text(), "score", m.score())).toList());
        }
        JsonNode response;
        try {
            response = client.post().uri("/v1/teach").body(Map.of(
                    "request_id", UUID.randomUUID(), "role", "proposer", "locale", "zh-CN",
                    "facts", facts, "constraints", Map.of("max_new_terms", Math.max(0, Math.min(2, remaining)),
                            "forbidden_terms", forbiddenTerms)))
                    .retrieve().body(JsonNode.class);
        } catch (RestClientException e) {
            throw new ApiException(503, "AGENT_TEACH_UNAVAILABLE", "教学服务暂时不可用，请重试");
        }
        if (response == null || !"ok".equals(response.path("status").asText())) {
            throw new ApiException(503, "AGENT_TEACH_UNAVAILABLE", "教学服务本次未生成有效讲解，请重试");
        }
        JsonNode payload = response.path("payload");
        String explanation = payload.path("explanation").asText("");
        JsonNode newTerms = payload.path("new_terms");
        if (explanation.isBlank() || !newTerms.isArray() || newTerms.size() > 2) {
            throw new ApiException(503, "AGENT_TEACH_UNAVAILABLE", "教学服务返回的讲解格式有误");
        }
        List<ExplanationProposer.DeclaredTerm> declared = new ArrayList<>();
        for (JsonNode item : newTerms) {
            String termName = item.path("name").asText("");
            if (termName.isBlank()) throw new ApiException(503, "AGENT_TEACH_UNAVAILABLE", "教学服务返回的术语格式有误");
            declared.add(new ExplanationProposer.DeclaredTerm(termName, item.path("definition").asText(null)));
        }
        return new ExplanationProposer.Proposal(explanation, declared, response.path("model_calls"));
    }
}
