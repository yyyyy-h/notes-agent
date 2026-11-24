package com.notesagent.embedding;

import com.notesagent.api.ApiException;
import com.notesagent.terms.Term;
import com.notesagent.terms.TermRepository;
import com.notesagent.tenant.TenantContext;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 术语向量：回填、懒加载、相似度查询。
 *
 * <p>**定位**：同语言变体查重（幂等 / 幂等性 / 幂等操作）。
 * 跨语言别名（幂等 / idempotency）实测相似度只有 0.40，与无关词（0.46）无法区分，
 * 所以不拿它当跨语言依据——跨语言仍走"模型提议 + 用户确认"。
 */
@Service
public class EmbeddingService {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingService.class);

    /**
     * 同语言"很像，可能是同一个"的提示阈值。
     *
     * <p>bge-m3 实测（裸词）：幂等/幂等性 0.775、幂等/幂等操作 0.848、
     * 向量检索/向量搜索 0.932、而无关词 幂等/线程 只有 0.459。
     * 所以 0.70 是安全的分界线（0.80 会把"幂等性"漏掉）。
     */
    public static final double SUGGEST_THRESHOLD = 0.70;

    private final EmbeddingPort port;
    private final TermEmbeddingRepository repo;
    private final TermRepository terms;

    public EmbeddingService(EmbeddingPort port, TermEmbeddingRepository repo,
                            TermRepository terms) {
        this.port = port;
        this.repo = repo;
        this.terms = terms;
    }

    public boolean enabled() {
        return port.enabled();
    }

    /** 确保某个术语有向量；失败不抛（调用方按"没有向量"降级）。 */
    public boolean ensure(UUID ownerId, UUID termId) {
        if (!port.enabled()) {
            return false;
        }
        if (repo.modelOf(ownerId, termId).isPresent()) {
            return true;
        }
        try {
            Term term = terms.findById(ownerId, termId).orElse(null);
            if (term == null) {
                return false;
            }
            String display = term.names().stream().filter(Term.Name::canonical)
                    .map(Term.Name::display).findFirst().orElse(null);
            if (display == null) {
                return false;
            }
            String text = term.definition() == null || term.definition().isBlank()
                    ? display
                    : display + "：" + term.definition();
            EmbeddingPort.Result result = port.embed(text);
            repo.upsert(ownerId, termId, result.model(), result.vector(), result.dim());
            return true;
        } catch (Exception e) {
            log.warn("术语向量生成失败（不影响主流程）: term={} {}", termId, e.getMessage());
            return false;
        }
    }

    /**
     * 相似术语。
     *
     * @param threshold 低于此值不返回（<0 表示返回原始 top-k）
     */
    public List<Map<String, Object>> similar(UUID ownerId, UUID termId, int k, double threshold) {
        if (!port.enabled()) {
            return List.of();
        }
        if (!ensure(ownerId, termId)) {
            return List.of();
        }
        float[] vector = embedAgain(ownerId, termId);
        if (vector == null) {
            return List.of();
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (TermEmbeddingRepository.SimilarTerm s : repo.similar(ownerId, termId, vector, k)) {
            if (s.similarity() < threshold) {
                continue;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("termId", s.termId().toString());
            m.put("display", s.display());
            m.put("similarity", Math.round(s.similarity() * 1000) / 1000.0);
            out.add(m);
        }
        return out;
    }

    /**
     * 一次补齐缺失向量（批量调用，用于图谱布局前）。
     *
     * @return 补上的条数
     */
    public int ensureBatch(UUID ownerId, int limit) {
        if (!port.enabled()) {
            return 0;
        }
        List<TermEmbeddingRepository.MissingTerm> missing = repo.missing(ownerId, limit);
        if (missing.isEmpty()) {
            return 0;
        }
        java.util.List<String> texts = new ArrayList<>();
        java.util.List<UUID> ids = new ArrayList<>();
        for (TermEmbeddingRepository.MissingTerm m : missing) {
            texts.add(m.display());
            ids.add(m.termId());
        }
        try {
            java.util.List<EmbeddingPort.Result> results = port.embedBatch(texts);
            int done = 0;
            for (int i = 0; i < Math.min(results.size(), ids.size()); i++) {
                EmbeddingPort.Result r = results.get(i);
                repo.upsert(ownerId, ids.get(i), r.model(), r.vector(), r.dim());
                done++;
            }
            return done;
        } catch (Exception e) {
            log.warn("批量回填失败（不影响主流程）: {}", e.getMessage());
            return 0;
        }
    }

    /**
     * 用一段自然语言找最接近的术语（**语义兜底**，不是身份判定）。
     *
     * @param threshold 低于此相似度就返回空——宁可问用户，也不瞎猜
     */
    public java.util.Optional<TermEmbeddingRepository.SimilarTerm> closest(
            UUID ownerId, String text, double threshold) {
        if (!port.enabled() || text == null || text.isBlank()) {
            return java.util.Optional.empty();
        }
        try {
            float[] vector = port.embed(text).vector();
            var hits = repo.similarTo(ownerId, vector, 1);
            if (hits.isEmpty() || hits.get(0).similarity() < threshold) {
                return java.util.Optional.empty();
            }
            return java.util.Optional.of(hits.get(0));
        } catch (Exception e) {
            log.warn("语义兜底失败（不影响主流程）: {}", e.getMessage());
            return java.util.Optional.empty();
        }
    }

    /** 回填缺失向量（分批，避免一次调用过多）。 */
    public Map<String, Object> backfill(int limit) {
        UUID ownerId = TenantContext.require();
        if (!port.enabled()) {
            throw new ApiException(503, "EMBEDDING_DISABLED", "嵌入未启用");
        }
        long before = repo.countMissing(ownerId);
        int done = 0;
        int failed = 0;
        for (TermEmbeddingRepository.MissingTerm t : repo.missing(ownerId, limit)) {
            if (ensure(ownerId, t.termId())) {
                done++;
            } else {
                failed++;
            }
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("missingBefore", before);
        body.put("embedded", done);
        body.put("failed", failed);
        body.put("missingAfter", repo.countMissing(ownerId));
        return body;
    }

    private float[] embedAgain(UUID ownerId, UUID termId) {
        Term term = terms.findById(ownerId, termId).orElse(null);
        if (term == null) {
            return null;
        }
        String display = term.names().stream().filter(Term.Name::canonical)
                .map(Term.Name::display).findFirst().orElse(null);
        if (display == null) {
            return null;
        }
        String text = term.definition() == null || term.definition().isBlank()
                ? display
                : display + "：" + term.definition();
        try {
            return port.embed(text).vector();
        } catch (Exception e) {
            return null;
        }
    }
}
