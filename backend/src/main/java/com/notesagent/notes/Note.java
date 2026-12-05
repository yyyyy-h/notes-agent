package com.notesagent.notes;

import java.time.Instant;
import java.util.UUID;

/** 一条笔记。 */
public record Note(
        UUID id,
        UUID ownerId,
        String title,
        String body,
        String bodyFormat,
        String status,
        String source,
        UUID termId,
        UUID notebookId,
        Instant createdAt,
        Instant updatedAt,
        Instant deletedAt,
        com.fasterxml.jackson.databind.JsonNode mindMap,
        Boolean personalContext,
        boolean autoMemoryPaused) {
}
