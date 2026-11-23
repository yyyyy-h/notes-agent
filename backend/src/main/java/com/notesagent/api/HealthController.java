package com.notesagent.api;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 空壳健康检查。
 *
 * <p>只回答一件事：服务起来了、契约在。不依赖数据库、不依赖模型。
 * 后续切片接入真实依赖后，这里会区分 liveness 与 readiness。
 */
@RestController
@RequestMapping("/api")
public class HealthController {

    @GetMapping("/health")
    public Map<String, Object> health() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "UP");
        body.put("service", "notes-agent");
        body.put("apiVersion", "v1");
        return body;
    }
}
