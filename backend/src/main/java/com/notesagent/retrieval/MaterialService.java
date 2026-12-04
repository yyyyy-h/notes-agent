package com.notesagent.retrieval;

import com.notesagent.chat.ConversationRepository;
import com.notesagent.embedding.NoteDateRange;
import com.notesagent.embedding.NoteEmbeddingRepository;
import com.notesagent.embedding.NoteSearchService;
import com.notesagent.tenant.TenantContext;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;

/**
 * RAG 的"取材料"入口：把检索结果转成喂给模型的材料。
 *
 * <p>单独一层是为了**统一裁剪**：
 * · 条数上限（默认 3）、每条字数上限（800 字）；
 * · 低相似度的直接丢掉（阈值 0.35，宁缺毋滥）；
 * · 任何异常都降级为空列表——讲解不能因为检索坏了就失败。
 */
@Service
public class MaterialService {

    private static final Logger log = LoggerFactory.getLogger(MaterialService.class);

    /**
     * 低于这个相似度就不当材料（避免把无关笔记塞进上下文）。
     *
     * <p>实测（bge-m3，中文笔记）：相关命中 0.65 左右，无关 0.34–0.39，
     * 所以阈值取 0.45 —— 宁可少给材料，也不要把噪声喂给模型。
     */
    private static final double MIN_SIMILARITY = 0.45;

    private final NoteSearchService search;

    private final ConversationRepository conversations;

    public MaterialService(NoteSearchService search, ConversationRepository conversations) {
        this.search = search;
        this.conversations = conversations;
    }

    public List<Material> fromConversation(UUID conversationId) {
        if (conversationId == null) {
            return List.of();
        }
        return fromConversation(TenantContext.require(), conversationId);
    }

    public List<Material> fromConversation(UUID owner, UUID conversationId) {
        if (conversationId == null) return List.of();
        return conversations.noteSource(owner, conversationId)
                .filter(note -> hasText(note.excerpt()))
                .map(note -> List.of(new Material(note.title(), note.excerpt(), 1, note.noteId())))
                .orElseGet(List::of);
    }

    public List<Material> forQuery(String query, int limit, UUID conversationId) {
        List<Material> selected = fromConversation(conversationId);
        if (selected.isEmpty()) {
            return forQuery(query, limit);
        }
        UUID sourceId = selected.getFirst().noteId();
        return Stream.concat(selected.stream(), forQuery(query, limit).stream()
                        .filter(material -> !sourceId.equals(material.noteId())))
                .limit(limit)
                .toList();
    }

    public List<Map<String, String>> references(List<Material> materials) {
        return materials.stream()
                .filter(material -> material.noteId() != null)
                .map(material -> Map.of("noteId", material.noteId().toString(), "title", material.source()))
                .toList();
    }

    /** 为一次讲解/答疑取材料。失败返回空列表。 */
    public List<Material> forQuery(String query, int limit) {
        try {
            return toMaterials(search.search(query, limit));
        } catch (Exception e) {
            log.warn("取参考材料失败（降级为空）: {}", e.getMessage());
            return List.of();
        }
    }

    public List<Material> indexedNotesForQuery(String query, int limit, NoteDateRange range) {
        var hits = search.searchIndexed(query, limit, range);
        if (query == null || query.isBlank()) return hits.stream().map(MaterialService::toMaterial).toList();
        return toMaterials(hits);
    }

    public List<Material> personalNotes(NoteDateRange range, int limit) {
        return search.personalByDate(range, limit).stream().map(MaterialService::toMaterial).toList();
    }

    private static List<Material> toMaterials(List<NoteEmbeddingRepository.Hit> hits) {
        return hits.stream()
                .filter(h -> h.similarity() >= MIN_SIMILARITY)
                .filter(h -> hasText(h.snippet()))
                .map(MaterialService::toMaterial)
                .toList();
    }

    private static Material toMaterial(NoteEmbeddingRepository.Hit hit) {
        return new Material(hit.title(), hit.snippet(), hit.similarity(), hit.noteId(),
                hit.createdAt().toString(), hit.updatedAt().toString(), hit.truncated(), hit.summary());
    }

    /** 只给标题（前端展示"参考了哪些笔记"用）。 */
    public List<String> titles(List<Material> materials) {
        return materials.stream().map(Material::source).toList();
    }

    private static boolean hasText(String text) {
        return text != null && HtmlUtils.htmlUnescape(text).codePoints()
                .anyMatch(c -> !Character.isWhitespace(c) && !Character.isSpaceChar(c));
    }

    /** 当前租户（供调用方串联时使用，避免各处重复 require）。 */
    public java.util.UUID owner() {
        return TenantContext.require();
    }
}
