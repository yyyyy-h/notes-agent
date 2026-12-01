package com.notesagent.study;

import com.fasterxml.jackson.databind.JsonNode;
import com.notesagent.tenant.TenantAwareJdbc;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Repository;

@Repository
public class LearningPreferenceEvidence {
    private static final Logger log = LoggerFactory.getLogger(LearningPreferenceEvidence.class);
    private record Method(String field, String text) {}
    private static final Map<String, Method> METHODS = Map.of(
            "overview_first", new Method("structure", "先看整体和概念之间的关系，再讲细节。"),
            "example_first", new Method("examples", "先用具体例子建立直觉，再解释抽象概念。"),
            "shared_example", new Method("examples", "尽量沿用同一个例子来解释相关步骤。"),
            "step_by_step", new Method("pace", "把复杂机制拆成短步骤，逐步讲清。"),
            "prerequisites_on_demand", new Method("pace", "遇到卡点时再补必要前置，然后回到原问题。"));

    public record Signal(String method, Boolean supports, String evidence) {
        public static Signal read(JsonNode value) {
            return value.path("supports").isBoolean()
                    ? new Signal(value.path("method").asText(null), value.path("supports").asBoolean(),
                    value.path("evidence").asText(null)) : null;
        }
    }
    public record Suggestion(String field, String text, int conversations, List<String> evidence) {}

    private final TenantAwareJdbc jdbc;

    public LearningPreferenceEvidence(TenantAwareJdbc jdbc) {
        this.jdbc = jdbc;
    }

    public void record(UUID owner, UUID conversation, UUID source, String currentText, Signal signal) {
        if (conversation == null || source == null || signal == null || signal.method() == null
                || !METHODS.containsKey(signal.method()) || signal.supports() == null || signal.evidence() == null) return;
        String quote = signal.evidence().strip();
        int length = quote.codePointCount(0, quote.length());
        if (length < 2 || length > 200 || !currentText.contains(quote)) return;
        try {
            jdbc.inTenant(owner, sql -> sql.update("""
                    insert into app.learning_preference_evidence
                        (owner_id, conversation_id, source_message_id, method, supports, evidence)
                    select owner_id, conversation_id, id, ?, ?, ? from app.conversation_messages
                    where owner_id = ? and conversation_id = ? and id = ? and role = 'you'
                      and btrim(regexp_replace(content, '^(问|复述)[：:][[:space:]]*', '')) = ?
                      and strpos(content, ?) > 0
                    on conflict do nothing
                    """, signal.method(), signal.supports(), quote, owner, conversation, source,
                    currentText.replaceFirst("^(问|复述)[：:]\\s*", "").strip(), quote));
        } catch (DataAccessException e) {
            log.warn("学习偏好证据保存失败：{}", e.getClass().getSimpleName());
        }
    }

    public List<Suggestion> suggestions(UUID owner) {
        return jdbc.readInTenant(owner, sql -> sql.query("""
                with latest as (
                    select distinct on (e.method, e.conversation_id)
                           e.method, e.conversation_id, e.supports, e.evidence, m.created_at
                    from app.learning_preference_evidence e
                    join app.conversation_messages m on m.id = e.source_message_id
                    where e.owner_id = ?
                    order by e.method, e.conversation_id, m.created_at desc, m.id desc
                )
                select method, count(*), (array_agg(evidence order by created_at desc, conversation_id))[1:2]
                from latest group by method
                having count(*) >= 2 and bool_and(supports)
                order by count(*) desc, method
                """, (rs, i) -> {
                    Method method = METHODS.get(rs.getString(1));
                    return method == null ? null : new Suggestion(method.field(), method.text(), rs.getInt(2),
                            List.of((String[]) rs.getArray(3).getArray()));
                }, owner)).stream().filter(java.util.Objects::nonNull).toList();
    }
}
