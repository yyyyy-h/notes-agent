package com.notesagent.embedding;

import com.notesagent.notes.Note;
import com.notesagent.notes.NoteRepository;
import com.notesagent.tenant.TenantContext;
import java.util.List;
import java.util.UUID;
import java.util.Set;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * 笔记检索（RAG 的检索侧）。
 *
 * <p>三件事：
 * <ol>
 *   <li>**入库**：笔记保存/采用后，把正文编码成向量（失败不影响保存）；</li>
 *   <li>**懒回填**：检索前把还没有向量的笔记批量补上；</li>
 *   <li>**召回**：给定一段文字，返回最相近的几篇笔记。</li>
 * </ol>
 *
 * <p>向量不可用时仍可按标题和正文召回。
 */
@Service
public class NoteSearchService {

    private static final Logger log = LoggerFactory.getLogger(NoteSearchService.class);

    /** 召回条数上限（喂给模型的材料不要太多，否则挤掉讲解本身）。 */
    private static final int MAX_RECALL = 5;
    private static final Pattern WORD = Pattern.compile("\\p{IsHan}+|[\\p{L}\\p{N}_&&[^\\p{IsHan}]]+");

    private final NoteEmbeddingRepository embeddings;
    private final NoteRepository notes;
    private final ObjectProvider<EmbeddingPort> portProvider;
    private final NoteIndexSummary summaries;
    private final ThreadPoolExecutor summaryWorkers = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(64), Thread.ofVirtual().name("note-summary-", 0).factory());
    private final Semaphore backfillSlots = new Semaphore(2);
    private final Set<UUID> summarizing = ConcurrentHashMap.newKeySet();
    private final Set<UUID> backfilling = ConcurrentHashMap.newKeySet();

    public NoteSearchService(NoteEmbeddingRepository embeddings, NoteRepository notes,
                             ObjectProvider<EmbeddingPort> portProvider, NoteIndexSummary summaries) {
        this.embeddings = embeddings;
        this.notes = notes;
        this.portProvider = portProvider;
        this.summaries = summaries;
    }

    private EmbeddingPort port() {
        EmbeddingPort port = portProvider.getIfAvailable();
        return port != null && port.enabled() ? port : null;
    }

    static String plainText(String body) {
        return body == null ? "" : body.replaceAll("<[^>]*>", " ").replaceAll("\\s+", " ").trim();
    }

    /** 短笔记保留全文，长笔记的正文由全文摘要代替。 */
    static String indexText(String title, String body) {
        return (title == null ? "" : title) + "\n" + plainText(body);
    }

    /** 给一篇笔记建/更新向量（best-effort）。 */
    public void indexNote(UUID ownerId, Note note) {
        EmbeddingPort port = port();
        if (port == null || note == null) {
            return;
        }
        String plain = plainText(note.body());
        if (plain.codePointCount(0, plain.length()) > 2000) {
            queueSummary(ownerId, note.id(), port);
            return;
        }
        try {
            EmbeddingPort.Result result = port.embed(indexText(note.title(), plain));
            embeddings.upsertCurrent(ownerId, note, result.model(), result.vector(), null);
        } catch (Exception e) {
            log.warn("笔记向量化失败（不影响保存）: {}", e.getClass().getSimpleName());
        }
    }

    private void queueSummary(UUID owner, UUID id, EmbeddingPort port) {
        if (!summarizing.add(id)) return;
        try {
            summaryWorkers.execute(() -> {
                try {
                    for (int attempt = 0; attempt < 2; attempt++) {
                        Note current = notes.findById(owner, id).orElse(null);
                        if (current == null || !"active".equals(current.status())) return;
                        String plain = plainText(current.body());
                        if (plain.codePointCount(0, plain.length()) <= 2000
                                || embeddings.hasCurrentSummary(owner, current)) return;
                        String summary = summaries.generate(owner, current.title(), plain);
                        var result = port.embed(indexText(current.title(), summary));
                        if (embeddings.upsertCurrent(owner, current, result.model(), result.vector(), summary)) return;
                    }
                } catch (RuntimeException error) {
                    log.warn("长笔记摘要索引暂未完成: {}", error.getClass().getSimpleName());
                } finally {
                    summarizing.remove(id);
                }
            });
        } catch (RejectedExecutionException saturated) {
            // This note remains eligible for lazy backfill.
            summarizing.remove(id);
        }
    }

    @jakarta.annotation.PreDestroy
    void stopSummaryWorkers() {
        summaryWorkers.shutdownNow();
    }

    /** 把还没有向量的笔记补上（一次批量调用）。 */
    public int backfill(UUID ownerId, int limit) {
        EmbeddingPort port = port();
        if (port == null) {
            return 0;
        }
        List<UUID> missing = embeddings.missingNoteIds(ownerId, limit);
        if (missing.isEmpty()) {
            return 0;
        }
        var shortNotes = new java.util.ArrayList<Note>();
        for (UUID id : missing) {
            notes.findById(ownerId, id).ifPresent(note -> {
                String plain = plainText(note.body());
                if (plain.codePointCount(0, plain.length()) > 2000) queueSummary(ownerId, note.id(), port);
                else shortNotes.add(note);
            });
        }
        if (shortNotes.isEmpty()) {
            return 0;
        }
        try {
            List<EmbeddingPort.Result> results = port.embedBatch(shortNotes.stream()
                    .map(note -> indexText(note.title(), note.body())).toList());
            int done = 0;
            for (int i = 0; i < Math.min(results.size(), shortNotes.size()); i++) {
                if (embeddings.upsertCurrent(ownerId, shortNotes.get(i), results.get(i).model(),
                        results.get(i).vector(), null)) done++;
            }
            embeddings.pruneOrphans(ownerId);
            return done;
        } catch (Exception e) {
            log.warn("笔记批量向量化失败: {}", e.getMessage());
            return 0;
        }
    }

    /** 检索：给定文字，返回最相近的笔记。 */
    public List<NoteEmbeddingRepository.Hit> search(String query, int limit) {
        return search(query, limit, false);
    }

    public List<NoteEmbeddingRepository.Hit> search(String query, int limit, boolean agentOnly) {
        if (query == null || query.isBlank()) return List.of();
        UUID ownerId = TenantContext.require();
        scheduleBackfill(ownerId);
        try {
            return recall(ownerId, query, Math.clamp(limit, 1, MAX_RECALL), agentOnly, null);
        } catch (Exception e) {
            log.warn("笔记检索失败（不影响主流程）: {}", e.getMessage());
            return List.of();
        }
    }

    public List<NoteEmbeddingRepository.Hit> searchIndexed(String query, int limit, NoteDateRange range) {
        UUID owner = TenantContext.require();
        scheduleBackfill(owner);
        if (query == null || query.isBlank()) return embeddings.listByDate(owner, range, limit);
        return recall(owner, query, limit, false, range);
    }

    public List<NoteEmbeddingRepository.Hit> personalByDate(NoteDateRange range, int limit) {
        UUID owner = TenantContext.require();
        scheduleBackfill(owner);
        return embeddings.listByDate(owner, range, limit, true);
    }

    private void scheduleBackfill(UUID owner) {
        if (!backfilling.add(owner)) return;
        if (!backfillSlots.tryAcquire()) {
            backfilling.remove(owner);
            return;
        }
        Thread.startVirtualThread(() -> {
            try { backfill(owner, 24); }
            finally {
                backfilling.remove(owner);
                backfillSlots.release();
            }
        });
    }

    private static List<String> terms(String query) {
        var terms = new LinkedHashSet<String>();
        var words = WORD.matcher(query.toLowerCase(Locale.ROOT));
        while (words.find() && terms.size() < 100) {
            String word = words.group();
            int[] chars = word.codePoints().toArray();
            if (chars.length > 2 && Character.UnicodeScript.of(chars[0]) == Character.UnicodeScript.HAN) {
                for (int i = 1; i < chars.length && terms.size() < 100; i++)
                    terms.add(new String(chars, i - 1, 2));
            } else {
                terms.add(word);
            }
        }
        return List.copyOf(terms);
    }

    private List<NoteEmbeddingRepository.Hit> recall(UUID owner, String query, int limit,
                                                     boolean agentOnly, NoteDateRange range) {
        int pool = limit * 3;
        var lexical = embeddings.keywords(owner, query, terms(query), pool, agentOnly, range);
        var port = port();
        if (port == null) return lexical.stream().limit(limit).toList();
        List<NoteEmbeddingRepository.Hit> semantic;
        try {
            semantic = embeddings.search(owner, port.embed(query).vector(), pool, agentOnly, range);
        } catch (RuntimeException failure) {
            log.warn("向量召回失败，使用关键词结果: {}", failure.getClass().getSimpleName());
            return lexical.stream().limit(limit).toList();
        }
        if (lexical.isEmpty()) return semantic.stream().limit(limit).toList();
        // Reciprocal rank fusion. Weak vector neighbours cannot boost a lexical hit.
        var hits = new LinkedHashMap<UUID, NoteEmbeddingRepository.Hit>();
        var ranks = new LinkedHashMap<UUID, Double>();
        for (var lane : List.of(lexical, semantic)) {
            for (int i = 0; i < lane.size(); i++) {
                var hit = lane.get(i);
                hits.merge(hit.noteId(), hit, (a, b) -> a.similarity() >= b.similarity() ? a : b);
                double weight = hit.similarity() >= 0.45 ? 1.0 / (61 + i) : 0;
                ranks.merge(hit.noteId(), weight, Double::sum);
            }
        }
        var ranked = new ArrayList<>(hits.values());
        ranked.sort(Comparator.comparingDouble((NoteEmbeddingRepository.Hit h) -> ranks.get(h.noteId())).reversed());
        return ranked.stream().limit(limit).toList();
    }
}
