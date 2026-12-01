package com.notesagent.api;

import com.notesagent.terms.Term;
import com.notesagent.notes.NoteDraftService;
import com.notesagent.terms.TermMergeService;
import com.notesagent.terms.TermResolveService;
import com.notesagent.terms.TermService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 术语节点接口。 */
@RestController
@RequestMapping("/api/terms")
public class TermController {

    public record CreateTermRequest(
            @NotBlank @Size(max = 200) String name,
            @Size(max = 5000) String definition) {
    }

    public record AddAliasRequest(@NotBlank @Size(max = 200) String alias) {
    }

    public record MergeRequest(@NotNull UUID sourceTermId) {
    }

    private final TermService terms;
    private final TermMergeService merges;
    private final NoteDraftService noteDrafts;
    private final TermResolveService resolver;

    public TermController(TermService terms, TermMergeService merges,
                          NoteDraftService noteDrafts, TermResolveService resolver) {
        this.terms = terms;
        this.merges = merges;
        this.noteDrafts = noteDrafts;
        this.resolver = resolver;
    }

    @PostMapping
    public Map<String, Object> create(@Valid @RequestBody CreateTermRequest request) {
        return toJson(terms.create(request.name(), request.definition()));
    }

    /** 登记别名（幂等：同一术语重复登记同名别名不报错）。 */
    @PostMapping("/{id}/aliases")
    public Map<String, Object> addAlias(@PathVariable UUID id,
                                        @Valid @RequestBody AddAliasRequest request) {
        return toJson(terms.addAlias(id, request.alias()));
    }

    /** 为这个术语生成笔记草稿（用最近的讲解原文）。 */
    @PostMapping("/{id}/note-draft")
    public Map<String, Object> noteDraft(@PathVariable UUID id,
                                        @RequestHeader(name = "Idempotency-Key", required = false) UUID operationId) {
        return noteDrafts.createDraft(id, operationId == null ? UUID.randomUUID() : operationId);
    }

    /** 把 sourceTermId 合并进本术语（有依赖关系或有复述记录则拒绝）。 */
    @PostMapping("/{id}/merge")
    public Map<String, Object> merge(@PathVariable UUID id,
                                     @Valid @RequestBody MergeRequest request) {
        return merges.merge(id, request.sourceTermId());
    }

    @GetMapping
    public Map<String, Object> list() {
        List<Map<String, Object>> items = terms.list().stream().map(TermController::toJson).toList();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", items);
        body.put("total", items.size());
        return body;
    }

    @GetMapping("/{id}")
    public Map<String, Object> get(@PathVariable UUID id) {
        return toJson(terms.get(id));
    }

    /** 从一句话里认出已有术语（"对LightRAG做一下展开" → LightRAG）。 */
    @GetMapping("/resolve")
    public Map<String, Object> resolve(
            @org.springframework.web.bind.annotation.RequestParam String text) {
        return resolver.resolve(text)
                .map(r -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("termId", r.name().termId().toString());
                    m.put("display", r.name().display());
                    m.put("status", r.name().status());
                    m.put("via", r.via());
                    m.put("similarity", r.similarity());
                    return m;
                })
                .orElseThrow(() -> new com.notesagent.api.ApiException(
                        404, "TERM_NOT_FOUND", "没认出这句话里指向哪个已有术语"));
    }

    /** 按名字查（聊天入口用）。未找到返回 404。 */
    @GetMapping("/lookup")
    public Map<String, Object> lookup(@org.springframework.web.bind.annotation.RequestParam String name) {
        return toJson(terms.lookup(name));
    }

    private static Map<String, Object> toJson(Term term) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", term.id().toString());
        m.put("status", term.status());
        m.put("definition", term.definition());
        m.put("names", term.names().stream()
                .map(n -> Map.of("display", n.display(), "kind", n.kind()))
                .toList());
        return m;
    }
}
