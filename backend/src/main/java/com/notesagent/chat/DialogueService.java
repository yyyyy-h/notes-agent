package com.notesagent.chat;

import com.notesagent.study.LearningPreferences;
import com.notesagent.study.LearningPreferenceEvidence;
import com.notesagent.study.StudyDataAccess;
import com.notesagent.study.SessionRepository;
import com.notesagent.study.FormalNodeMemory;
import com.notesagent.ask.AskService;
import com.notesagent.ask.AnswerPort;
import com.notesagent.api.StudyDataController;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notesagent.api.ApiException;
import com.notesagent.tenant.TenantContext;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/** Java gateway for the Python conversational planner and node agent. */
@Service
public class DialogueService {
    private final LearningPreferences.Store preferences;
    private final LearningPreferenceEvidence learningEvidence;
    private final ConversationRepository conversations;
    private final ObjectMapper mapper;
    private final RestClient client;
    private final boolean enabled;
    private final StudyDataAccess studyData;
    private final SessionRepository sessions;
    private final AskService studyAnswers;

    public DialogueService(LearningPreferences.Store preferences, LearningPreferenceEvidence learningEvidence,
                           ConversationRepository conversations, ObjectMapper mapper, StudyDataAccess studyData,
                           SessionRepository sessions, AskService studyAnswers,
                           @Value("${agent.enabled:false}") boolean enabled,
                           @Value("${agent.base-url}") String baseUrl,
                           @Value("${agent.timeout-seconds:60}") int timeout,
                           @Value("${TEACHING_SCENE_TOKEN:}") String token) {
        this.preferences = preferences;
        this.learningEvidence = learningEvidence;
        this.conversations = conversations;
        this.mapper = mapper;
        this.studyData = studyData;
        this.sessions = sessions;
        this.studyAnswers = studyAnswers;
        this.enabled = enabled && !token.isBlank();
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(timeout * 6L + 10));
        client = RestClient.builder().baseUrl(baseUrl).requestFactory(factory)
                .defaultHeaders(headers -> headers.setBearerAuth(token)).build();
    }

    public Map<String, Object> respond(UUID conversation, UUID session, String text) {
        return respond(TenantContext.require(), conversation, session, text, null);
    }

    public SseEmitter stream(UUID conversation, UUID session, String text) {
        UUID owner = TenantContext.require();
        var emitter = new SseEmitter(0L);
        Thread.startVirtualThread(() -> {
            try {
                send(emitter, "ready", Map.of());
                var reply = respond(owner, conversation, session, text, stage -> send(emitter, "stage", stage));
                send(emitter, "done", reply);
            } catch (ApiException error) {
                send(emitter, "error", Map.of("code", error.code(), "message", error.getMessage(), "status", error.status()));
            } catch (RuntimeException error) {
                send(emitter, "error", Map.of("code", "DIALOGUE_UNAVAILABLE", "message", unavailable().getMessage()));
            } finally {
                emitter.complete();
            }
        });
        return emitter;
    }

    private void send(SseEmitter emitter, String name, Object payload) {
        try {
            emitter.send(SseEmitter.event().name(name).data(mapper.writeValueAsString(payload)));
        } catch (IOException | IllegalStateException ignored) {
            // The reply can still finish and be saved if the browser disconnects.
        }
    }

    private Map<String, Object> respond(UUID owner, UUID conversation, UUID requestedSession,
                                        String text, Consumer<String> progress) {
        if (!enabled) throw unavailable();
        List<ConversationRepository.Message> messages = List.of();
        if (conversation != null) {
            conversations.title(owner, conversation)
                    .orElseThrow(() -> new ApiException(404, "CONVERSATION_NOT_FOUND", "对话不存在"));
            messages = conversations.messagesForDialogue(owner, conversation);
        }
        UUID sessionId = conversation == null ? requestedSession : conversations.studyState(owner, conversation)
                .map(ConversationRepository.StudyState::sessionId).orElse(null);
        if (requestedSession != null && !requestedSession.equals(sessionId)) {
            throw staleStudy();
        }
        var studySession = sessionId == null ? null : sessions.find(owner, sessionId).orElse(null);
        UUID currentTerm = studySession == null || !"active".equals(studySession.status())
                ? null : studySession.currentTermId();
        var lessonIds = lessonTerms(messages);
        UUID contextTerm = currentTerm != null ? currentTerm : lessonIds.stream().findFirst().orElse(null);
        var studyNode = contextTerm == null ? null
                : studyAnswers.prepareNode(owner, conversation, contextTerm, currentTerm == null ? "discussion" : null);
        var body = new LinkedHashMap<String, Object>();
        UUID requestId = UUID.randomUUID();
        body.put("requestId", requestId);
        body.put("conversationId", conversation);
        body.put("text", text);
        if (studyNode != null) {
            var facts = mapper.valueToTree(studyNode.facts());
            var node = (com.fasterxml.jackson.databind.node.ObjectNode) facts;
            node.put("previousLessonAvailable", lessonIds.stream().anyMatch(id -> !id.equals(contextTerm)));
            node.put("canDraftCurrent", studyNode.facts().explanation() != null
                    && !"queued".equals(studyNode.facts().phase()) && !"unknown".equals(studyNode.facts().phase()));
            body.put("studyNode", node);
        }
        preferences.addTo(owner, body);
        List<ConversationRepository.Message> currentTopic = messages;
        UUID topic = conversation;
        UUID nodeScope = null;
        UUID checkpoint = null;
        UUID sourceMessageId = null;
        boolean foundNodeBoundary = false;
        for (var message : messages.reversed()) {
            if (message.meta() == null || !("agent".equals(message.role()) || "plan".equals(message.role()))) continue;
            try {
                JsonNode meta = mapper.readTree(message.meta());
                if ("plan".equals(message.role()) && "done".equals(meta.path("state").asText())) {
                    if (checkpoint == null) checkpoint = message.id();
                    if (!foundNodeBoundary) {
                        currentTopic = messages.subList(messages.indexOf(message) + 1, messages.size());
                        topic = message.id();
                    }
                    break;
                }
                JsonNode previous = meta.path("discussion");
                if (!body.containsKey("previous") && "agent".equals(message.role()) && previous.isObject()) {
                    checkpoint = message.id();
                    body.put("previous", previous);
                    if (meta.path("nodeScope").isTextual()) {
                        nodeScope = UUID.fromString(meta.path("nodeScope").asText());
                    }
                    if (meta.path("nodeContext").isObject()) body.put("nodeContext", meta.path("nodeContext"));
                }
                if (!foundNodeBoundary && "agent".equals(message.role()) && meta.path("resetNode").asBoolean()) {
                    int start = messages.indexOf(message);
                    if (start > 0 && "you".equals(messages.get(start - 1).role())) start--;
                    currentTopic = messages.subList(start, messages.size());
                    topic = message.id();
                    foundNodeBoundary = true;
                }
            } catch (com.fasterxml.jackson.core.JsonProcessingException | IllegalArgumentException ignored) {
                // Historical metadata is optional.
            }
        }
        List<Map<String, String>> recent = new ArrayList<>();
        body.put("topicId", topic);
        if (nodeScope == null) nodeScope = topic;
        body.put("nodeScopeId", nodeScope);
        for (var message : currentTopic) {
            if (("you".equals(message.role()) || "agent".equals(message.role())) && !message.content().isBlank()) {
                recent.add(Map.of("role", message.role(), "text", message.content(), "id", message.id().toString()));
            }
        }
        if (!recent.isEmpty() && recent.getLast().get("role").equals("you")
                && recent.getLast().get("text").equals(text)) {
            sourceMessageId = UUID.fromString(recent.getLast().get("id"));
            body.put("sourceMessageId", sourceMessageId);
            recent.removeLast();
        }
        body.put("recent", recent);
        JsonNode response;
        var stages = new ArrayList<String>();
        long startedAt = System.nanoTime();
        try (var grant = studyData.allowNotes(owner);
             var prerequisite = currentTerm == null ? null : studyData.allowPrerequisite(owner, currentTerm)) {
            var request = client.post().uri(progress == null
                            ? "/internal/teaching/dialogue" : "/internal/teaching/dialogue/stream")
                    .header("X-Owner-Id", owner.toString())
                    .header(StudyDataController.CAPABILITY, grant.token());
            if (prerequisite != null) request.header("X-Prerequisite-Capability", prerequisite.token());
            var prepared = request.body(body);
            response = progress == null
                    ? prepared.retrieve().body(JsonNode.class)
                    : prepared.exchange((ignored, stream) -> {
                        if (!stream.getStatusCode().is2xxSuccessful()) throw unavailable();
                        try (var lines = new BufferedReader(new InputStreamReader(stream.getBody(), StandardCharsets.UTF_8))) {
                            return readDialogueStream(lines, stage -> {
                                stages.add(stage);
                                progress.accept(stage);
                            });
                        }
                    });
        } catch (RestClientException e) {
            throw new ApiException(503, "DIALOGUE_UNAVAILABLE", "对话服务暂时不可用，请稍后重试（请求 " + requestId + "）");
        }
        if (response == null) throw unavailable();
        JsonNode usage = response.path("usage");
        if (!usage.isArray()) usage = mapper.createArrayNode();
        if (currentTerm != null && (!sessions.find(owner, sessionId).filter(studySession::equals).isPresent()
                || !studyAnswers.currentPhase(owner, currentTerm).equals(studyNode.facts().phase()))) {
            throw staleStudy();
        }
        if ("workflow".equals(response.path("action").asText()) && studyNode != null) {
            return Map.of("action", "workflow", "studyAction", response.path("studyAction").asText(),
                    "usage", usage);
        }
        if ("study".equals(response.path("action").asText())) {
            String goal = limit(response.path("goal").asText("").strip(), 200);
            if (!goal.isBlank()) {
                var result = new LinkedHashMap<String, Object>();
                result.put("action", "study");
                result.put("goal", goal);
                result.put("requestId", requestId.toString());
                result.put("usage", usage);
                JsonNode intent = response.path("studyIntent");
                if (conversation != null && intent.isObject()) {
                    if (!conversations.saveStudyHandoff(owner, conversation, checkpoint, requestId, goal, intent.toString())) {
                        throw ApiException.conflict("DIALOGUE_STATE_CHANGED", "对话状态已更新，请重试这条消息。");
                    }
                    result.put("studyHandoffId", requestId.toString());
                    learningEvidence.record(owner, conversation, sourceMessageId, text,
                            LearningPreferenceEvidence.Signal.read(response.path("preferenceSignal")));
                }
                return result;
            }
        }
        if (!"reply".equals(response.path("action").asText())) throw unavailable();
        String answer = response.path("answer").asText("");
        JsonNode discussion = response.path("discussion");
        if (answer.isBlank() || !discussion.isObject()) throw unavailable();
        JsonNode references = response.path("materialReferences");
        JsonNode toolTrace = response.path("toolTrace");
        var studyMeta = new java.util.concurrent.atomic.AtomicReference<String>();
        if (conversation != null) {
            var meta = mapper.createObjectNode().put("dialogueRequestId", requestId.toString());
            UUID nextScope = response.path("resetNode").asBoolean() ? requestId : nodeScope;
            if (nextScope != null) meta.put("nodeScope", nextScope.toString());
            meta.set("discussion", discussion);
            if (!usage.isEmpty()) meta.set("usage", usage);
            if (references.isArray() && !references.isEmpty()) meta.set("references", references);
            if (toolTrace.isObject()) meta.set("toolTrace", toolTrace);
            if (!stages.isEmpty()) {
                meta.put("progressMs", Duration.ofNanos(System.nanoTime() - startedAt).toMillis());
                meta.set("progressStages", mapper.valueToTree(stages));
            }
            if (response.path("nodeContext").isObject()) meta.set("nodeContext", response.path("nodeContext"));
            if (response.path("resetNode").asBoolean()) meta.put("resetNode", true);
            UUID learnerMessageId = sourceMessageId;
            if (!conversations.appendDialogueMessage(owner, conversation, checkpoint, UUID.randomUUID(), answer, () -> {
                if (currentTerm != null) {
                    String label = finishStudyAnswer(owner, conversation, learnerMessageId, text, response, studyNode, toolTrace);
                    studyMeta.set(label);
                    meta.put("meta", label);
                }
                return meta.toString();
            })) {
                throw ApiException.conflict("DIALOGUE_STATE_CHANGED", "对话状态已更新，请重试这条消息。");
            }
            if (currentTerm == null) learningEvidence.record(owner, conversation, sourceMessageId, text,
                    LearningPreferenceEvidence.Signal.read(response.path("preferenceSignal")));
        } else if (currentTerm != null) {
            studyMeta.set(finishStudyAnswer(owner, null, null, text, response, studyNode, toolTrace));
        }
        var result = new LinkedHashMap<String, Object>(Map.of(
                "action", "reply", "answer", answer, "requestId", requestId.toString(), "usage", usage));
        if (references.isArray() && !references.isEmpty()) result.put("materialReferences", references);
        if (toolTrace.isObject()) result.put("toolTrace", toolTrace);
        if (studyMeta.get() != null) result.put("meta", studyMeta.get());
        return result;
    }

    private String finishStudyAnswer(UUID owner, UUID conversation, UUID source, String text,
                                     JsonNode response, AskService.StudyNode node, JsonNode toolTrace) {
        var correction = response.path("correction");
        var note = correction.isObject() ? new FormalNodeMemory.Correction(correction.path("evidence").asText(),
                correction.path("understood").asText(), correction.path("blocker").asText()) : null;
        String prerequisite = response.path("expandedPrerequisite").asText(null);
        var tool = toolTrace.isObject()
                ? new AnswerPort.ToolRun(toolTrace, prerequisite, prerequisite != null, List.of()) : null;
        var declarations = new ArrayList<String>();
        response.path("newTerms").forEach(item -> declarations.add(item.asText()));
        var answer = new AnswerPort.Answer(response.path("answer").asText(), declarations, null, note,
                response.path("resumeEvidence").asText(null),
                LearningPreferenceEvidence.Signal.read(response.path("preferenceSignal")), tool);
        // Streaming requests execute on a virtual thread. The response can also be non-streaming.
        boolean restoreTenant = TenantContext.current().isPresent();
        if (!restoreTenant) TenantContext.set(owner);
        try {
            var effects = studyAnswers.finish(owner, conversation, source,
                    text.replaceFirst("^(问|复述)[：:]\\s*", "").strip(), "brief", node, answer, List.of());
            List<String> labels = new ArrayList<>();
            labels.add(prerequisite == null ? "答疑 · 不影响学习进度" : "补充前置 · " + prerequisite);
            if (Boolean.TRUE.equals(effects.get("savedReturnPoint"))) labels.add("已保存补课返回点");
            if (Boolean.TRUE.equals(effects.get("resumedOriginalLesson"))) labels.add("已回到原问题");
            if (effects.containsKey("nodeCorrectionVersion")) labels.add("已记录节点纠正 v" + effects.get("nodeCorrectionVersion"));
            return String.join(" · ", labels);
        } finally {
            if (!restoreTenant) TenantContext.clear();
        }
    }

    private List<UUID> lessonTerms(List<ConversationRepository.Message> messages) {
        List<UUID> terms = new ArrayList<>();
        for (var message : messages.reversed()) {
            if (!"agent".equals(message.role()) || message.meta() == null) continue;
            try {
                var term = mapper.readTree(message.meta()).path("lessonTermId");
                if (term.isTextual()) terms.add(UUID.fromString(term.asText()));
            } catch (com.fasterxml.jackson.core.JsonProcessingException | IllegalArgumentException ignored) {
                // Older messages may not have a usable associated lesson.
            }
        }
        return terms;
    }

    private JsonNode readDialogueStream(BufferedReader lines, Consumer<String> progress) throws IOException {
        for (String line; (line = lines.readLine()) != null;) {
            JsonNode event = mapper.readTree(line);
            if (event.has("error")) throw unavailable();
            if (event.path("result").isObject()) return event.path("result");
            String stage = event.path("stage").asText();
            if ("planner".equals(stage) || "node".equals(stage) || "compression".equals(stage)) progress.accept(stage);
        }
        throw unavailable();
    }

    public JsonNode trace(UUID requestId) {
        UUID owner = TenantContext.require();
        if (!enabled) throw unavailable();
        try {
            return client.get().uri("/internal/teaching/dialogue/traces/{request}", requestId)
                    .header("X-Owner-Id", owner.toString()).retrieve().body(JsonNode.class);
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) {
                throw new ApiException(404, "DIALOGUE_TRACE_NOT_FOUND", "对话调用记录不存在");
            }
            throw unavailable();
        } catch (RestClientException e) {
            throw unavailable();
        }
    }

    private static String limit(String value, int max) {
        return value.substring(0, value.offsetByCodePoints(0, Math.min(max, value.codePointCount(0, value.length()))));
    }

    private static ApiException unavailable() {
        return new ApiException(503, "DIALOGUE_UNAVAILABLE", "对话服务暂时不可用，请稍后重试");
    }

    private static ApiException staleStudy() {
        return ApiException.conflict("STUDY_STATE_CHANGED", "学习进度已更新，请重试这条消息。");
    }
}
