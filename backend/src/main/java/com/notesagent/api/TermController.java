package com.notesagent.api;

import com.notesagent.terms.Term;
import com.notesagent.terms.TermService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 术语节点接口（切片 2：只做存在性与名称，状态迁移在切片 3）。 */
@RestController
@RequestMapping("/api/terms")
public class TermController {

    public record CreateTermRequest(
            @NotBlank @Size(max = 200) String name,
            @Size(max = 5000) String definition) {
    }

    public record AddAliasRequest(@NotBlank @Size(max = 200) String alias) {
    }

    private final TermService terms;

    public TermController(TermService terms) {
        this.terms = terms;
    }

    @PostMapping
    public Map<String, Object> create(@Valid @RequestBody CreateTermRequest request) {
        return toJson(terms.create(request.name(), request.definition()));
    }

    @PostMapping("/{id}/aliases")
    public Map<String, Object> addAlias(@PathVariable UUID id,
                                        @Valid @RequestBody AddAliasRequest request) {
        return toJson(terms.addAlias(id, request.alias()));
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
        m.put("names", term.names().stream().map(n -> {
            Map<String, Object> nm = new LinkedHashMap<>();
            nm.put("display", n.display());
            nm.put("kind", n.kind());
            return nm;
        }).toList());
        return m;
    }
}
