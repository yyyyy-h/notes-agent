package com.notesagent.embedding;

import com.notesagent.api.ApiException;
import com.notesagent.notes.Note;
import com.notesagent.notes.NoteRepository;
import com.notesagent.tenant.TenantContext;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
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
 * <p>失败一律 fail-closed：没有向量能力就返回空，讲解照常进行，只是没有"参考材料"。
 */
@Service
public class NoteSearchService {

    private static final Logger log = LoggerFactory.getLogger(NoteSearchService.class);

    /** 召回条数上限（喂给模型的材料不要太多，否则挤掉讲解本身）。 */
    private static final int MAX_RECALL = 5;

    private final NoteEmbeddingRepository embeddings;
    private final NoteRepository notes;
    private final ObjectProvider<EmbeddingPort> portProvider;

    public NoteSearchService(NoteEmbeddingRepository embeddings, NoteRepository notes,
                             ObjectProvider<EmbeddingPort> portProvider) {
        this.embeddings = embeddings;
        this.notes = notes;
        this.portProvider = portProvider;
    }

    private EmbeddingPort port() {
        EmbeddingPort port = portProvider.getIfAvailable();
        return port != null && port.enabled() ? port : null;
    }

    /** 一篇笔记的检索文本：标题 + 去标签正文（截断，避免超长）。 */
    static String indexText(String title, String body) {
        String plain = body == null ? "" : body.replaceAll("<[^>]*>", " ").replaceAll("\\s+", " ").trim();
        if (plain.length() > 2000) {
            plain = plain.substring(0, 2000);
        }
        return (title == null ? "" : title) + "\n" + plain;
    }

    /** 给一篇笔记建/更新向量（best-effort）。 */
    public void indexNote(UUID ownerId, Note note) {
        EmbeddingPort port = port();
        if (port == null || note == null) {
            return;
        }
        try {
            EmbeddingPort.Result result = port.embed(indexText(note.title(), note.body()));
            embeddings.upsert(ownerId, note.id(), result.model(), result.vector());
        } catch (Exception e) {
            log.warn("笔记向量化失败（不影响保存）: {}", e.getMessage());
        }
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
        List<String> texts = new ArrayList<>();
        UUID currentOwner = TenantContext.require();
        for (UUID id : missing) {
            notes.findById(currentOwner, id)
                    .ifPresent(n -> texts.add(indexText(n.title(), n.body())));
        }
        if (texts.isEmpty()) {
            return 0;
        }
        try {
            List<EmbeddingPort.Result> results = port.embedBatch(texts);
            int done = 0;
            for (int i = 0; i < Math.min(results.size(), missing.size()); i++) {
                embeddings.upsert(ownerId, missing.get(i), results.get(i).model(),
                        results.get(i).vector());
                done++;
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
        EmbeddingPort port = port();
        if (port == null || query == null || query.isBlank()) {
            return List.of();
        }
        UUID ownerId = TenantContext.require();
        backfill(ownerId, 50);
        try {
            return recall(port, ownerId, query, limit, agentOnly);
        } catch (Exception e) {
            log.warn("笔记检索失败（不影响主流程）: {}", e.getMessage());
            return List.of();
        }
    }

    public List<NoteEmbeddingRepository.Hit> searchIndexed(String query, int limit) {
        EmbeddingPort port = port();
        if (port == null) throw new ApiException(503, "NOTE_SEARCH_UNAVAILABLE", "笔记检索暂不可用");
        return recall(port, TenantContext.require(), query, limit, false);
    }

    private List<NoteEmbeddingRepository.Hit> recall(EmbeddingPort port, UUID owner, String query,
                                                     int limit, boolean agentOnly) {
        float[] vector = port.embed(query).vector();
        return embeddings.search(owner, vector, Math.min(Math.max(limit, 1), MAX_RECALL), agentOnly);
    }
}
