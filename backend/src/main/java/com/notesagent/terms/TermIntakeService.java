package com.notesagent.terms;

import com.notesagent.api.ApiException;
import com.notesagent.tenant.TenantContext;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * 术语入库（讲解过程中"引入新术语"的落点）。
 *
 * <p>规则：讲解里声明的新术语会被**创建（若不存在）+ 入队**。
 * 入队即 `unknown → queued`（M63），因为规则 3 要求新术语先入队再解释。
 *
 * <p>若声明的名字已是一个**已确认**的术语，说明这不是"新术语"（应作为锚点直接使用），
 * 因此拒绝——否则可以通过"把旧词当新词引入"来绕过预算。
 */
@Service
public class TermIntakeService {

    private final TermRepository terms;
    private final QueueService queue;

    public TermIntakeService(TermRepository terms, QueueService queue) {
        this.terms = terms;
        this.queue = queue;
    }

    /**
     * 按名称取回或创建术语，并入队。
     *
     * @return termId
     */
    public UUID introduce(String displayName, String definition) {
        UUID ownerId = TenantContext.require();
        String key = TermNameNormalizer.key(displayName);

        Optional<String> existingKeyOwner = terms.findNameOwnerDisplay(ownerId, key);
        if (existingKeyOwner.isPresent()) {
            // 名字已被占用：只能复用已有术语，且它必须是"还没确认"的
            UUID existingId = terms.findTermIdByNameKey(ownerId, key).orElseThrow();
            String status = terms.findStatus(ownerId, existingId).orElse("unknown");
            if ("confirmed".equals(status) || "declared_known".equals(status)) {
                throw new ApiException(409, "TERM_ALREADY_KNOWN",
                        "该名称已是已知术语（" + existingKeyOwner.get() + "），应作为锚点使用，不能当新术语引入");
            }
            queue.enqueueIfAbsent(existingId);
            return existingId;
        }

        // 繁简同形（幂等 / 冪等）：视为同一个概念，复用 + 补别名，不再新建
        java.util.Optional<TermRepository.UnconfirmedName> scriptTwin =
                terms.findByLookupKey(ownerId, TermNameNormalizer.lookupKey(displayName));
        if (scriptTwin.isPresent()
                && !scriptTwin.get().nameKey().equals(key)) {
            UUID twinId = scriptTwin.get().termId();
            terms.insertName(UUID.randomUUID(), ownerId, twinId, key, displayName.trim(), "alias");
            queue.enqueueIfAbsent(twinId);
            return twinId;
        }

        Term created = create(displayName, key, definition);
        queue.enqueueIfAbsent(created.id());
        return created.id();
    }

    private Term create(String displayName, String key, String definition) {
        UUID ownerId = TenantContext.require();
        UUID termId = UUID.randomUUID();
        terms.insertTerm(termId, ownerId);
        terms.insertName(UUID.randomUUID(), ownerId, termId, key, displayName.trim(), "canonical");
        if (definition != null && !definition.isBlank()) {
            terms.setDefinition(ownerId, termId, definition);
        }
        return terms.findById(ownerId, termId).orElseThrow();
    }
}
