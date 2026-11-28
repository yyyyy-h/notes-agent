package com.notesagent.study;

import com.fasterxml.jackson.annotation.JsonRawValue;
import com.fasterxml.jackson.databind.JsonNode;
import com.notesagent.chat.ConversationRepository;
import com.notesagent.chat.ConversationRepository.AcceptedPlan;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/** 迁移桥接：Python 保存教学现场与计划快照，Java 会话仍提供正式的学习位点。 */
@Component
public class TeachingSceneBridge {
    private static final Logger log = LoggerFactory.getLogger(TeachingSceneBridge.class);
    private static final String PATH = "/internal/teaching/scenes/{conversation}/{session}/{term}";
    private static final String PLAN_PATH = "/internal/teaching/plans/{conversation}/{session}/{version}";
    private final RestClient client;
    private final ConversationRepository conversations;
    private final SessionRepository sessions;
    private final boolean enabled;

    public record SceneKey(UUID owner, UUID conversation, UUID session, UUID term) {
    }

    public record Scene(String explanation, TeachingTask task) {
    }

    private record PlanWrite(@JsonRawValue String plan) {
    }

    public TeachingSceneBridge(ConversationRepository conversations, SessionRepository sessions,
                               @Value("${agent.base-url}") String baseUrl,
                               @Value("${TEACHING_SCENE_ENABLED:false}") boolean enabled,
                               @Value("${TEACHING_SCENE_TOKEN:}") String token) {
        this.conversations = conversations;
        this.sessions = sessions;
        this.enabled = enabled && !token.isBlank();
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofSeconds(5));
        client = RestClient.builder().baseUrl(baseUrl).requestFactory(factory)
                .defaultHeaders(headers -> headers.setBearerAuth(token)).build();
    }

    public Optional<SceneKey> key(UUID owner, UUID conversation, UUID term) {
        if (!enabled || conversation == null) return Optional.empty();
        return conversations.studyState(owner, conversation)
                .map(ConversationRepository.StudyState::sessionId)
                .map(session -> new SceneKey(owner, conversation, session, term));
    }

    public Optional<SceneKey> activeKey(UUID owner, UUID conversation, UUID term) {
        return key(owner, conversation, term).filter(key -> sessions.find(owner, key.session())
                .filter(session -> term.equals(session.currentTermId()) && "active".equals(session.status()))
                .isPresent());
    }

    public Optional<Scene> read(SceneKey key) {
        try {
            return Optional.ofNullable(client.get().uri(PATH, key.conversation(), key.session(), key.term())
                            .header("X-Owner-Id", key.owner().toString()).retrieve().body(Scene.class))
                    .filter(scene -> scene.explanation() != null && !scene.explanation().isBlank());
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() != 404) log.warn("教学现场读取失败：HTTP {}", e.getStatusCode().value());
        } catch (RestClientException e) {
            log.warn("教学现场读取失败：{}", e.getClass().getSimpleName());
        }
        return Optional.empty();
    }

    public void save(SceneKey key, Scene scene) {
        try {
            client.put().uri(PATH, key.conversation(), key.session(), key.term())
                    .header("X-Owner-Id", key.owner().toString())
                    .body(scene).retrieve().toBodilessEntity();
        } catch (RestClientException e) {
            log.warn("教学现场保存失败：{}", e.getClass().getSimpleName());
        }
    }

    public String resolvePlan(UUID owner, UUID conversation, AcceptedPlan plan) {
        if (!enabled) return plan.json();
        try {
            JsonNode response = client.get().uri(PLAN_PATH, conversation, plan.sessionId(), plan.versionId())
                    .header("X-Owner-Id", owner.toString()).retrieve().body(JsonNode.class);
            if (response != null && response.path("plan").isObject()) {
                return response.path("plan").toString();
            }
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) {
                savePlan(owner, conversation, plan);
            } else {
                log.warn("教学计划读取失败：HTTP {}", e.getStatusCode().value());
            }
        } catch (RestClientException e) {
            log.warn("教学计划读取失败：{}", e.getClass().getSimpleName());
        }
        return plan.json();
    }

    public void savePlan(UUID owner, UUID conversation, AcceptedPlan plan) {
        if (!enabled) return;
        try {
            client.put().uri(PLAN_PATH, conversation, plan.sessionId(), plan.versionId())
                    .header("X-Owner-Id", owner.toString())
                    .body(new PlanWrite(plan.json())).retrieve().toBodilessEntity();
        } catch (RestClientResponseException e) {
            log.warn("教学计划保存失败：HTTP {}", e.getStatusCode().value());
        } catch (RestClientException e) {
            log.warn("教学计划保存失败：{}", e.getClass().getSimpleName());
        }
    }
}
