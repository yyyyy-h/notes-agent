package com.notesagent.terms;

import com.notesagent.tenant.TenantContext;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * 从一句自然语言里认出"你说的是哪个已有术语"。
 *
 * <p>确定性实现（不调模型），三级回退：
 * <ol>
 *   <li>整句直接查（含繁简查重键）；</li>
 *   <li>剥掉常见外壳（对/关于/展开讲讲/做一下展开/细讲…）再查；</li>
 *   <li>在句子里找**最长的已登记名称**（长名优先，避免"RAG"抢先于"LightRAG"）。</li>
 * </ol>
 */
@Service
public class TermResolveService {

    /** 常见口语外壳，长串优先剥离。 */
    private static final List<String> WRAPPERS = List.of(
            "做一下展开", "展开讲讲", "详细讲讲", "仔细讲讲", "展开讲", "细讲", "多讲讲",
            "是什么意思", "是什么", "怎么理解", "如何理解", "讲一下", "讲讲", "说说",
            "帮我", "请问", "关于", "对", "的", "？", "?", "。", "，", ",", " ");

    private final TermRepository terms;

    public TermResolveService(TermRepository terms) {
        this.terms = terms;
    }

    public Optional<TermRepository.UnconfirmedName> resolve(String rawText) {
        UUID ownerId = TenantContext.require();
        String text = rawText == null ? "" : rawText.trim();
        if (text.isEmpty()) {
            return Optional.empty();
        }

        // 1) 整句
        UUID exact = terms.findTermIdByNameKey(ownerId, TermNameNormalizer.key(text))
                .or(() -> terms.findByLookupKey(ownerId, TermNameNormalizer.lookupKey(text))
                        .map(TermRepository.UnconfirmedName::termId))
                .orElse(null);
        if (exact != null) {
            return byId(ownerId, exact);
        }

        // 2) 剥外壳
        String stripped = stripWrappers(text);
        if (!stripped.isEmpty() && !stripped.equals(text)) {
            UUID byStripped = terms.findTermIdByNameKey(ownerId, TermNameNormalizer.key(stripped))
                    .or(() -> terms.findByLookupKey(ownerId,
                                    TermNameNormalizer.lookupKey(stripped))
                            .map(TermRepository.UnconfirmedName::termId))
                    .orElse(null);
            if (byStripped != null) {
                return byId(ownerId, byStripped);
            }
        }

        // 3) 句子里最长的已登记名称
        String lowered = TermNameNormalizer.normalizeV1(text);
        List<TermRepository.UnconfirmedName> hits = terms.listAllNames(ownerId).stream()
                .filter(n -> lowered.contains(n.nameKey()))
                .sorted(Comparator
                        .comparingInt((TermRepository.UnconfirmedName n) -> n.nameKey().length())
                        .reversed())
                .toList();
        return hits.isEmpty() ? Optional.empty() : Optional.of(hits.get(0));
    }

    private Optional<TermRepository.UnconfirmedName> byId(UUID ownerId, UUID termId) {
        return terms.listAllNames(ownerId).stream()
                .filter(n -> n.termId().equals(termId))
                .findFirst();
    }

    private static String stripWrappers(String text) {
        String s = text;
        boolean changed = true;
        while (changed) {
            changed = false;
            for (String w : WRAPPERS) {
                if (s.startsWith(w) && s.length() > w.length()) {
                    s = s.substring(w.length()).trim();
                    changed = true;
                }
                if (s.endsWith(w) && s.length() > w.length()) {
                    s = s.substring(0, s.length() - w.length()).trim();
                    changed = true;
                }
            }
        }
        return s;
    }
}
