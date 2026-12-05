package com.notesagent.api;

import com.notesagent.notes.Note;
import com.notesagent.notes.NoteAdoptService;
import com.notesagent.notes.NoteDraftService;
import com.notesagent.notes.NoteService;
import com.notesagent.embedding.NoteSearchService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 笔记接口。全部要求已登录（TenantContext.require 在服务层）。 */
@RestController
@RequestMapping("/api/notes")
public class NoteController {

    public record CreateNoteRequest(
            @NotBlank @Size(max = 200) String title,
            @Size(max = 200000) String body,
            String notebookId,
            String bodyFormat) {
    }

    public record UpdateNoteRequest(
            @Size(min = 1, max = 200) String title,
            @Size(max = 200000) String body,
            String bodyFormat) {
    }

    public record ConversationDraftRequest(@NotNull UUID conversationId, @NotNull UUID sourceMessageId) {}

    private final NoteService notes;
    private final NoteDraftService drafts;
    private final NoteAdoptService adopts;
    private final NoteSearchService search;

    public NoteController(NoteService notes, NoteDraftService drafts,
                          NoteAdoptService adopts, NoteSearchService search) {
        this.notes = notes;
        this.drafts = drafts;
        this.adopts = adopts;
        this.search = search;
    }

    @PostMapping
    public Map<String, Object> create(@Valid @RequestBody CreateNoteRequest request,
                                      @RequestHeader(value = "X-Note-Time-Zone", required = false) String timeZone) {
        UUID notebook = request.notebookId() == null || request.notebookId().isBlank()
                ? null : UUID.fromString(request.notebookId());
        return toJson(notes.create(request.title(), request.body(), notebook,
                request.bodyFormat(), noteTimeZone(timeZone)));
    }

    @PostMapping("/conversation-draft")
    public Map<String, Object> conversationDraft(@Valid @RequestBody ConversationDraftRequest request,
            @RequestHeader("Idempotency-Key") UUID operationId) {
        return drafts.createConversationDraft(request.conversationId(), request.sourceMessageId(), operationId);
    }

    @GetMapping
    public Map<String, Object> list(
            @org.springframework.web.bind.annotation.RequestParam(required = false) String notebookId,
            @org.springframework.web.bind.annotation.RequestParam(required = false) Boolean unfiled,
            @org.springframework.web.bind.annotation.RequestParam(required = false) Boolean agentGenerated) {
        boolean unfiledOnly = Boolean.TRUE.equals(unfiled);
        UUID notebook = notebookId == null || notebookId.isBlank()
                ? null : UUID.fromString(notebookId);
        List<Map<String, Object>> items =
                notes.list(notebook, unfiledOnly, Boolean.TRUE.equals(agentGenerated)).stream().map(NoteController::toJson).toList();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", items);
        body.put("total", items.size());
        return body;
    }

    /** 语义检索自己的笔记（也是讲解时"参考材料"的来源）。 */
    @GetMapping("/search")
    public Map<String, Object> search(
            @org.springframework.web.bind.annotation.RequestParam String q,
            @org.springframework.web.bind.annotation.RequestParam(defaultValue = "5") int limit,
            @org.springframework.web.bind.annotation.RequestParam(defaultValue = "false") boolean agentGenerated) {
        var hits = search.search(q, limit, agentGenerated);
        List<Map<String, Object>> items = hits.stream().map(h -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", h.noteId().toString());
            m.put("title", h.title());
            m.put("snippet", h.snippet());
            m.put("score", h.similarity());
            m.put("source", h.source());
            m.put("updatedAt", h.updatedAt().toString());
            return m;
        }).toList();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", items);
        body.put("total", items.size());
        return body;
    }

    /** 采用草稿：笔记转正 + 概念/关系入图谱（同一事务）。 */
    @PostMapping("/{id}/adopt")
    public Map<String, Object> adopt(@PathVariable UUID id) {
        return adopts.adopt(id);
    }

    /** 把笔记移到另一个笔记本（notebookId 为空表示未分类）。 */
    @PatchMapping("/{id}/notebook")
    public Map<String, Object> move(@PathVariable UUID id,
                                    @RequestBody Map<String, String> body) {
        String raw = body.get("notebookId");
        UUID notebook = raw == null || raw.isBlank() ? null : UUID.fromString(raw);
        notes.move(id, notebook);
        return Map.of("id", id.toString(),
                "notebookId", notebook == null ? "" : notebook.toString());
    }

    @GetMapping("/{id}")
    public Map<String, Object> get(@PathVariable UUID id) {
        return toJson(notes.get(id));
    }

    @PatchMapping("/{id}")
    public Map<String, Object> update(@PathVariable UUID id,
                                      @Valid @RequestBody UpdateNoteRequest request,
                                      @RequestHeader(value = "X-Note-Time-Zone", required = false) String timeZone) {
        return toJson(notes.update(id, request.title(), request.body(), request.bodyFormat(), noteTimeZone(timeZone)));
    }

    private static String noteTimeZone(String value) {
        if (value == null) return null;
        if ("UTC".equals(value) || (value.contains("/") && java.time.ZoneId.getAvailableZoneIds().contains(value))) return value;
        throw new ApiException(400, "INVALID_TIME_ZONE", "无法识别当前时区");
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@PathVariable UUID id) {
        notes.delete(id);
        return Map.of("ok", true);
    }

    private static Map<String, Object> toJson(Note note) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", note.id().toString());
        m.put("title", note.title());
        m.put("body", note.body());
        m.put("bodyFormat", note.bodyFormat());
        m.put("personalContext", note.personalContext());
        m.put("autoMemoryPaused", note.autoMemoryPaused());
        if (note.mindMap() != null) m.put("mindMap", note.mindMap());
        m.put("status", note.status());
        m.put("source", note.source());
        m.put("termId", note.termId() == null ? null : note.termId().toString());
        m.put("notebookId", note.notebookId() == null ? null : note.notebookId().toString());
        m.put("createdAt", note.createdAt().toString());
        m.put("updatedAt", note.updatedAt().toString());
        return m;
    }
}
