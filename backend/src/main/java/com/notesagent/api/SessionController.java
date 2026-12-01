package com.notesagent.api;

import com.notesagent.study.StudyWorkflowClient;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 学习会话接口。 */
@RestController
@RequestMapping("/api/sessions")
public class SessionController {

    public record StartSessionRequest(@NotNull UUID targetTermId) {
    }

    private final StudyWorkflowClient sessions;

    public SessionController(StudyWorkflowClient sessions) {
        this.sessions = sessions;
    }

    @PostMapping
    public Map<String, Object> start(@Valid @RequestBody StartSessionRequest request) {
        return sessions.start(request.targetTermId());
    }

    @GetMapping("/{id}")
    public Map<String, Object> get(@PathVariable UUID id) {
        return sessions.get(id);
    }

    /** 推进。未确认就调用会得到 409 STALL_NOT_CONFIRMED——这是刻意的。 */
    @PostMapping("/{id}/next")
    public Map<String, Object> next(@PathVariable UUID id) {
        return sessions.next(id);
    }
}
