package com.notesagent.notes;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.notesagent.api.ApiException;
import com.notesagent.study.StepRepository;
import com.notesagent.terms.Term;
import com.notesagent.terms.TermRepository;
import com.notesagent.tenant.TenantContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.StreamSupport;
import org.springframework.stereotype.Service;

/**
 * 笔记草稿：Agent 写，用户决定要不要。
 *
 * <p>草稿（status=draft）**不进检索语料**，采用后（status=active）才算正式笔记。
 */
@Service
public class NoteDraftService {

    private final NotePort port;
    private final NoteRepository notes;
    private final TermRepository terms;
    private final StepRepository steps;
    private final NoteDraftOperations operations;
    private final ObjectMapper mapper = new ObjectMapper();

    public NoteDraftService(NotePort port, NoteRepository notes, TermRepository terms,
                            StepRepository steps, NoteDraftOperations operations) {
        this.port = port;
        this.notes = notes;
        this.terms = terms;
        this.steps = steps;
        this.operations = operations;
    }

    /**
     * 为某个术语生成笔记草稿（用该术语最近一次讲解原文）。
     *
     * <p>讲解原文存在 session_steps 里，所以刷新后也能生成，不依赖前端传回。
     */
    public Map<String, Object> createDraft(UUID termId, UUID operationId) {
        UUID ownerId = TenantContext.require();
        var claim = operations.claim(ownerId, operationId, termId);
        if (claim.noteId() != null) {
            return readDraft(ownerId, claim.noteId());
        }
        try {
            return generateAndSave(ownerId, termId, operationId, claim.leaseId());
        } catch (RuntimeException cause) {
            try {
                operations.release(ownerId, operationId, claim.leaseId());
            } catch (RuntimeException releaseFailure) {
                cause.addSuppressed(releaseFailure);
            }
            throw cause;
        }
    }

    private Map<String, Object> generateAndSave(UUID ownerId, UUID termId, UUID operationId, UUID leaseId) {
        if (!port.enabled()) {
            throw new ApiException(503, "NOTE_DISABLED", "笔记生成未启用");
        }
        Term term = terms.findById(ownerId, termId)
                .orElseThrow(() -> new ApiException(404, "TERM_NOT_FOUND", "术语不存在"));
        String termName = term.names().stream().filter(Term.Name::canonical)
                .map(Term.Name::display).findFirst()
                .orElseThrow(() -> new ApiException(404, "TERM_NOT_FOUND", "术语没有规范名"));

        String explanation = steps.latestExplanation(ownerId, termId)
                .orElseThrow(() -> new ApiException(409, "NO_EXPLANATION",
                        "这个术语还没有讲解内容，先生成讲解再记笔记"));

        List<String> anchors = terms.listAllNames(ownerId).stream()
                .filter(n -> "confirmed".equals(n.status()) || "declared_known".equals(n.status()))
                .map(TermRepository.UnconfirmedName::display)
                .distinct()
                .limit(8)
                .toList();

        NotePort.Draft draft = port.generate(operationId, termName, explanation, anchors);

        UUID noteId = UUID.randomUUID();
        String extraction = toJson(Map.of(
                "concepts", draft.concepts().stream()
                        .map(c -> Map.of("name", c.name(),
                                "definition", c.definition() == null ? "" : c.definition()))
                        .toList(),
                "relations", draft.relations().stream()
                        .map(r -> Map.of("from", r.from(), "to", r.to(),
                                "type", r.type(), "why", r.why() == null ? "" : r.why()))
                        .toList()));
        var provenanceFields = new LinkedHashMap<String, Object>(Map.of(
                "source", "agent",
                "prompt_version", draft.promptVersion(),
                "model", draft.model(),
                "operation_id", operationId));
        if (draft.toolRun() != null) {
            provenanceFields.put("tool", Map.of("name", "prepare_note_draft",
                    "version", draft.toolRun().version(), "call_id", draft.toolRun().callId(),
                    "elapsed_ms", draft.toolRun().elapsedMs()));
        }
        String provenance = toJson(provenanceFields);

        operations.complete(ownerId, operationId, leaseId, noteId,
                () -> notes.insertDraft(noteId, ownerId, draft.title(), draft.body(), termId, extraction, provenance));
        var result = readDraft(ownerId, noteId);
        if (draft.usage() != null && draft.usage().isArray()) result.put("usage", draft.usage());
        return result;
    }

    private Map<String, Object> readDraft(UUID ownerId, UUID noteId) {
        var note = notes.findRaw(ownerId, noteId)
                .orElseThrow(() -> new ApiException(404, "NOTE_DRAFT_REMOVED", "这份笔记草稿已删除"));
        JsonNode extraction;
        try {
            extraction = mapper.readTree((String) note.get("extraction"));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("笔记抽取数据无效", e);
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("noteId", noteId.toString());
        body.put("title", note.get("title"));
        body.put("body", note.get("body"));
        body.put("concepts", StreamSupport.stream(extraction.path("concepts").spliterator(), false)
                .map(c -> c.path("name").asText()).toList());
        body.put("relations", StreamSupport.stream(extraction.path("relations").spliterator(), false)
                .map(r -> r.path("from").asText() + " -[" + r.path("type").asText()
                        + "]-> " + r.path("to").asText()).toList());
        body.put("status", note.get("status"));
        return body;
    }

    private String toJson(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception e) {
            return "{}";
        }
    }
}
