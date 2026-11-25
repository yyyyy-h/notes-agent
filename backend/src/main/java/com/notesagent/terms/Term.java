package com.notesagent.terms;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** 术语节点（与图3 的状态机对应，状态迁移在切片 3 实现）。 */
public record Term(
        UUID id,
        UUID ownerId,
        String definition,
        String status,
        int version,
        Instant confirmedAt,
        Instant createdAt,
        Instant updatedAt,
        List<Name> names) {

    /** 一条名称（规范名或别名）。 */
    public record Name(UUID id, String display, String nameKey, String kind) {
        public boolean canonical() {
            return "canonical".equals(kind);
        }
    }
}
