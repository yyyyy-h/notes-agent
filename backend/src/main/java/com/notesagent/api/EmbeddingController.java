package com.notesagent.api;

import com.notesagent.embedding.EmbeddingService;
import com.notesagent.tenant.TenantContext;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 术语向量：回填与相似度查询（同语言变体查重）。 */
@RestController
@RequestMapping("/api")
public class EmbeddingController {

    private final EmbeddingService embeddings;

    public EmbeddingController(EmbeddingService embeddings) {
        this.embeddings = embeddings;
    }

    /** 回填还没有向量的术语（分批）。 */
    @PostMapping("/embeddings/backfill")
    public Map<String, Object> backfill(@RequestParam(defaultValue = "50") int limit) {
        return embeddings.backfill(Math.min(Math.max(limit, 1), 200));
    }

    /**
     * 与某个术语最相近的其他术语。
     *
     * <p>threshold 默认 0.70（实测分界：变体 0.78~0.93，无关词 0.46）；
     * 传 0 可以看到原始 top-k（跨语言通常只有 0.4 左右，不适合自动判断）。
     */
    @GetMapping("/terms/{id}/similar")
    public Map<String, Object> similar(@PathVariable UUID id,
                                       @RequestParam(defaultValue = "3") int k,
                                       @RequestParam(defaultValue = "0.7") double threshold) {
        var items = embeddings.similar(TenantContext.require(), id,
                Math.min(Math.max(k, 1), 20), threshold);
        return Map.of("items", items, "total", items.size(),
                "threshold", threshold, "enabled", embeddings.enabled());
    }
}
