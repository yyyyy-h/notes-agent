package com.notesagent.api;

import com.notesagent.notes.NotebookService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 笔记本接口：笔记的分层容器。 */
@RestController
@RequestMapping("/api/notebooks")
public class NotebookController {

    public record NotebookRequest(@NotBlank @Size(max = 60) String name) {
    }

    private final NotebookService notebooks;

    public NotebookController(NotebookService notebooks) {
        this.notebooks = notebooks;
    }

    @GetMapping
    public Map<String, Object> list() {
        return notebooks.list();
    }

    @PostMapping
    public Map<String, Object> create(@Valid @RequestBody NotebookRequest request) {
        return notebooks.create(request.name());
    }

    @PatchMapping("/{id}")
    public Map<String, Object> rename(@PathVariable UUID id,
                                      @Valid @RequestBody NotebookRequest request) {
        return notebooks.rename(id, request.name());
    }

    /** 删除笔记本：里面的笔记移到"未分类"，不会丢。 */
    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@PathVariable UUID id) {
        notebooks.delete(id);
        return Map.of("deleted", true);
    }
}
