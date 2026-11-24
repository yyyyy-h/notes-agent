package com.notesagent.terms;

import com.notesagent.api.ApiException;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * 术语服务（切片 2 只做"存在性"与"名称"，状态迁移在切片 3）。
 *
 * <p>名称唯一性是本产品的关键约束：规范名与别名共用一张表，
 * 所以"给 A 加别名 X"时如果 X 已是 B 的规范名，必须拒绝——否则同一名字指向两个节点。
 */
@Service
public class TermService {

    private static final int LIST_LIMIT = 200;

    private final TermRepository terms;

    public TermService(TermRepository terms) {
        this.terms = terms;
    }

    public Term create(String displayName, String definition) {
        UUID ownerId = com.notesagent.tenant.TenantContext.require();
        String key = TermNameNormalizer.key(displayName);
        assertNameFree(ownerId, key);

        UUID termId = UUID.randomUUID();
        terms.insertTerm(termId, ownerId);
        terms.insertName(UUID.randomUUID(), ownerId, termId, key, displayName.trim(), "canonical");
        return terms.findById(ownerId, termId).orElseThrow(TermService::notFound);
    }

    public Term addAlias(UUID termId, String alias) {
        UUID ownerId = com.notesagent.tenant.TenantContext.require();
        terms.findById(ownerId, termId).orElseThrow(TermService::notFound);

        String key = TermNameNormalizer.key(alias);
        UUID owner = terms.findTermIdByNameKey(ownerId, key).orElse(null);
        if (termId.equals(owner)) {
            // 已经是这个术语的名字：幂等返回
            return terms.findById(ownerId, termId).orElseThrow(TermService::notFound);
        }
        assertNameFree(ownerId, key);

        terms.insertName(UUID.randomUUID(), ownerId, termId, key, alias.trim(), "alias");
        return terms.findById(ownerId, termId).orElseThrow(TermService::notFound);
    }

    public Term get(UUID termId) {
        UUID ownerId = com.notesagent.tenant.TenantContext.require();
        return terms.findById(ownerId, termId).orElseThrow(TermService::notFound);
    }

    /**
     * 按名字查术语（规范名或别名）。聊天入口用它判断"这个知识点是不是已经建过了"。
     * 找不到 → 404 TERM_NOT_FOUND（前端据此创建）。
     */
    public Term lookup(String name) {
        UUID ownerId = com.notesagent.tenant.TenantContext.require();
        String key = TermNameNormalizer.key(name);
        UUID termId = terms.findTermIdByNameKey(ownerId, key)
                .or(() -> terms.findByLookupKey(ownerId, TermNameNormalizer.lookupKey(name))
                        .map(TermRepository.UnconfirmedName::termId))
                .orElseThrow(TermService::notFound);
        return terms.findById(ownerId, termId).orElseThrow(TermService::notFound);
    }

    public java.util.List<Term> list() {
        return terms.list(com.notesagent.tenant.TenantContext.require(), LIST_LIMIT);
    }

    private void assertNameFree(UUID ownerId, String key) {
        terms.findNameOwnerDisplay(ownerId, key).ifPresent(existing -> {
            throw new ApiException(409, "TERM_NAME_CONFLICT",
                    "名称已被占用: " + existing);
        });
    }

    private static ApiException notFound() {
        return new ApiException(404, "TERM_NOT_FOUND", "术语不存在");
    }
}
