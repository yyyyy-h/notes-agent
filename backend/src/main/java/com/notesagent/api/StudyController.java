package com.notesagent.api;

import com.notesagent.study.ExplanationService;
import com.notesagent.study.StudyWorkflowClient;
import com.notesagent.chat.DialogueService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 学习动作接口（术语级）。
 *
 * <p>学习进度与判定由 Python Workflow 执行。
 */
@RestController
@RequestMapping("/api/terms")
public class StudyController {

    public record ExplanationRequest(
            @NotBlank @Size(max = 5000) String text,
            java.util.List<NewTermRequest> newTerms) {
    }

    public record NewTermRequest(
            @NotBlank @Size(max = 200) String name,
            @Size(max = 5000) String definition) {
    }

    public record RestatementRequest(
            @NotBlank @Size(max = 5000) String text,
            @NotBlank String idempotencyKey,
            UUID sessionId) {
    }

    public record ConfirmRequest(@NotNull UUID recitationId) {
    }

    public record AbandonRequest(@NotBlank String reason) {
    }

    public record RelearnRequest(UUID sessionId) {
    }

    private final StudyWorkflowClient workflow;
    private final ExplanationService explanations;
    private final com.notesagent.study.teach.TeachService teachService;
    private final com.notesagent.ask.AskService askService;

    public StudyController(StudyWorkflowClient workflow, ExplanationService explanations,
                           com.notesagent.study.teach.TeachService teachService,
                           com.notesagent.ask.AskService askService) {
        this.workflow = workflow;
        this.explanations = explanations;
        this.teachService = teachService;
        this.askService = askService;
    }

    public record AskRequest(@NotBlank @Size(max = 2000) String question, String style, UUID conversationId,
                             UUID sourceMessageId) {
    }

    /** 追问：答疑不改变学习状态（随时可以问）。 */
    @PostMapping("/{id}/ask")
    public Map<String, Object> ask(@PathVariable UUID id,
                                   @Valid @RequestBody AskRequest request) {
        return askService.ask(id, request.question(), request.style(), request.conversationId(), request.sourceMessageId());
    }

    /** 自认掌握：判定未通过时，用户宣布自己会了（证据标记为 self）。 */
    @PostMapping("/{id}/self-confirm")
    public Map<String, Object> selfConfirm(@PathVariable UUID id) {
        return workflow.change(id, "self-confirm", null, null);
    }

    /**
     * 流式讲解（SSE）：边生成边推，校验通过才算数。
     * 前端只需用 fetch + ReadableStream 读事件，不需要 EventSource（我们要带 Bearer）。
     */
    @org.springframework.web.bind.annotation.GetMapping(
            value = "/{id}/teach/stream",
            produces = org.springframework.http.MediaType.TEXT_EVENT_STREAM_VALUE)
    public org.springframework.web.servlet.mvc.method.annotation.SseEmitter teachStream(
            @PathVariable UUID id,
            @org.springframework.web.bind.annotation.RequestParam(required = false) UUID conversationId) {
        return teachService.streamTeach(id, conversationId);
    }

    public record TeachStreamRequest(UUID conversationId, @Valid DialogueService.NodeModel nodeModel, String timeZone,
                                     boolean reteach) {}

    @PostMapping(value = "/{id}/teach/stream", produces = org.springframework.http.MediaType.TEXT_EVENT_STREAM_VALUE)
    public org.springframework.web.servlet.mvc.method.annotation.SseEmitter teachStream(
            @PathVariable UUID id, @RequestBody @Valid TeachStreamRequest request) {
        java.time.ZoneId zone;
        try {
            zone = request.timeZone() == null ? java.time.ZoneOffset.UTC : java.time.ZoneId.of(request.timeZone());
        } catch (java.time.DateTimeException e) {
            throw new ApiException(400, "INVALID_TIME_ZONE", "无法识别当前时区");
        }
        return teachService.streamTeach(id, request.conversationId(), request.nodeModel(), zone, request.reteach());
    }

    /**
     * **让 Agent 讲解**：模型生成 → 内核校验（预算/未定义词）→ 不合格带原因重试。
     * 这是学习者视角讲解的唯一入口。
     */
    @PostMapping("/{id}/teach")
    public Map<String, Object> teach(@PathVariable UUID id) {
        return teachService.teach(id);
    }

    /**
     * 提交讲解。**必须带文本**：预算与未定义词校验都依赖它。
     * 同一目标术语的多次提交会累计到同一个教学段（重试不重置预算）。
     *
     * <p>注：这是内核侧入口（Agent 生成后提交用）。学习者请用 `POST /{id}/teach`。
     */
    @PostMapping("/{id}/explain")
    public Map<String, Object> explain(@PathVariable UUID id,
                                       @Valid @RequestBody ExplanationRequest request) {
        var newTerms = request.newTerms() == null ? java.util.List.<ExplanationService.NewTerm>of()
                : request.newTerms().stream()
                        .map(t -> new ExplanationService.NewTerm(t.name(), t.definition()))
                        .toList();
        return explanations.explain(id, null, request.text(), newTerms);
    }

    @PostMapping("/{id}/restatement")
    public Map<String, Object> restatement(@PathVariable UUID id,
                                           @Valid @RequestBody RestatementRequest request) {
        return workflow.restate(id, request.sessionId(), request.text(), request.idempotencyKey());
    }

    @PostMapping("/{id}/confirm")
    public Map<String, Object> confirm(@PathVariable UUID id,
                                       @Valid @RequestBody ConfirmRequest request) {
        return workflow.confirm(id, request.recitationId());
    }

    @PostMapping("/{id}/retry")
    public Map<String, Object> retry(@PathVariable UUID id) {
        return workflow.change(id, "retry", null, null);
    }

    @PostMapping("/{id}/abandon")
    public Map<String, Object> abandon(@PathVariable UUID id,
                                       @Valid @RequestBody AbandonRequest request) {
        return workflow.change(id, "abandon", null, request.reason());
    }

    @PostMapping("/{id}/relearn")
    public Map<String, Object> relearn(@PathVariable UUID id,
                                       @RequestBody(required = false) RelearnRequest request) {
        return workflow.change(id, "relearn", request == null ? null : request.sessionId(), null);
    }
}
