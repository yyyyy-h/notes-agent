package com.notesagent.embedding;

import java.util.List;
import java.util.UUID;

/**
 * 嵌入端口（Python agent 服务的 `/v1/embed`）。
 *
 * <p>只负责"文本 → 向量"。**检索/比较在 Java 的 SQL 里做**（pgvector），
 * 这样租户隔离仍然只有一份实现。
 */
public interface EmbeddingPort {

    record Result(float[] vector, String model, int dim) {
    }

    Result embed(String text);

    /** 批量嵌入；默认逐个调用（实现可按需覆盖为一次 HTTP）。 */
    default java.util.List<Result> embedBatch(java.util.List<String> texts) {
        java.util.List<Result> out = new java.util.ArrayList<>(texts.size());
        for (String t : texts) {
            out.add(embed(t));
        }
        return out;
    }

    /** 未启用时返回 false，调用方据此降级（不要让讲解/建档因此失败）。 */
    boolean enabled();

    /** 供测试/降级使用的空实现。 */
    List<Float> EMPTY = List.of();
}
