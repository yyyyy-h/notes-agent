package com.notesagent.embedding;

import com.notesagent.api.ApiException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

public record NoteDateRange(Instant start, Instant end, boolean updated) {
    public static NoteDateRange parse(LocalDate start, LocalDate end, String field, String timeZone) {
        if (start == null || end == null || !end.isAfter(start)
                || !("created".equals(field) || "updated".equals(field)) || timeZone == null) {
            throw invalid();
        }
        try {
            var zone = ZoneId.of(timeZone);
            return new NoteDateRange(start.atStartOfDay(zone).toInstant(), end.atStartOfDay(zone).toInstant(),
                    "updated".equals(field));
        } catch (DateTimeException e) {
            throw invalid();
        }
    }

    String column() {
        return updated ? "n.updated_at" : "n.created_at";
    }

    private static ApiException invalid() {
        return new ApiException(400, "INVALID_NOTE_DATE_RANGE", "笔记检索日期范围无效");
    }
}
