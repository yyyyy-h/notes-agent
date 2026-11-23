package com.notesagent.api;

import com.notesagent.terms.QueueService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 待解释队列接口。 */
@RestController
@RequestMapping("/api/queue")
public class QueueController {

    public record EnqueueRequest(@NotNull UUID termId) {
    }

    private final QueueService queue;

    public QueueController(QueueService queue) {
        this.queue = queue;
    }

    @PostMapping
    public Map<String, Object> enqueue(@Valid @RequestBody EnqueueRequest request) {
        return queue.enqueue(request.termId());
    }

    @PostMapping("/pop")
    public Map<String, Object> pop() {
        return queue.popHead();
    }

    @GetMapping
    public Map<String, Object> list() {
        List<Map<String, Object>> items = queue.list();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", items);
        body.put("total", items.size());
        return body;
    }
}
