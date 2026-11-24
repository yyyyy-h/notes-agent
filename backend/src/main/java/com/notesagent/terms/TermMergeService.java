package com.notesagent.terms;

import com.notesagent.api.ApiException;
import com.notesagent.tenant.TenantContext;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * 术语"安全合并"（别名登记沿用 TermService.addAlias，避免两套实现）。
 *
 * <p>**合并的边界**（有意保守）：只允许把"干净的新词"并进已有术语。
 * 有依赖关系、或有复述记录的词一律拒绝——那种合并要迁移边/历史，风险高，
 * 应该由人确认后单独处理，不能一键糊过去。
 */
@Service
public class TermMergeService {

    private final TermRepository terms;

    public TermMergeService(TermRepository terms) {
        this.terms = terms;
    }

    /**
     * 把 source 合并进 target：source 的规范名登记为 target 的别名，然后归档 source。
     *
     * <p>拒绝条件（409）：
     * <ul>
     *   <li>source 参与任何活跃边（计划/知识层）</li>
     *   <li>source 有复述记录</li>
     *   <li>两者是同一个术语</li>
     * </ul>
     */
    public Map<String, Object> merge(UUID targetTermId, UUID sourceTermId) {
        UUID ownerId = TenantContext.require();
        if (targetTermId.equals(sourceTermId)) {
            throw new ApiException(400, "SAME_TERM", "不能和自己合并");
        }

        Term target = terms.findById(ownerId, targetTermId)
                .orElseThrow(() -> new ApiException(404, "TARGET_NOT_FOUND", "目标术语不存在"));
        Term source = terms.findById(ownerId, sourceTermId)
                .orElseThrow(() -> new ApiException(404, "SOURCE_NOT_FOUND", "待合并术语不存在"));

        long edges = terms.countActiveEdges(ownerId, sourceTermId);
        if (edges > 0) {
            throw new ApiException(409, "MERGE_HAS_EDGES",
                    "该术语已参与 " + edges + " 条依赖关系，不能自动合并；请先处理关系");
        }
        long recitations = terms.countRecitations(ownerId, sourceTermId);
        if (recitations > 0) {
            throw new ApiException(409, "MERGE_HAS_HISTORY",
                    "该术语已有 " + recitations + " 条复述记录，不能自动合并；请手动处理");
        }

        String sourceName = source.names().stream().filter(Term.Name::canonical)
                .map(Term.Name::display).findFirst()
                .orElseThrow(() -> new ApiException(404, "SOURCE_NOT_FOUND", "待合并术语没有名称"));
        String targetName = target.names().stream().filter(Term.Name::canonical)
                .map(Term.Name::display).findFirst().orElse("?");

        String key = TermNameNormalizer.key(sourceName);
        UUID ownerOfKey = terms.findTermIdByNameKey(ownerId, key).orElse(null);
        // 名字本来就属于 source（常见情况）→ 可以搬；属于第三个术语才是冲突
        if (ownerOfKey != null && !ownerOfKey.equals(targetTermId)
                && !ownerOfKey.equals(sourceTermId)) {
            throw new ApiException(409, "ALIAS_TAKEN", "该名称已属于另一个术语");
        }
        if (ownerOfKey == null) {
            terms.insertName(UUID.randomUUID(), ownerId, targetTermId, key, sourceName, "alias");
        } else if (ownerOfKey.equals(sourceTermId)) {
            // 名字还在 source 名下：整行搬过去（唯一索引不允许重复插入）
            terms.moveName(ownerId, sourceTermId, targetTermId, key);
        }
        terms.archive(ownerId, sourceTermId);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("targetTermId", targetTermId.toString());
        body.put("targetName", targetName);
        body.put("mergedFrom", sourceName);
        body.put("status", "merged");
        return body;
    }
}
