package com.notesagent.study;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.notesagent.chat.ConversationRepository;
import com.notesagent.tenant.TenantAwareJdbc;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class FormalNodeMemory {
    private static final Logger log = LoggerFactory.getLogger(FormalNodeMemory.class);
    private final TenantAwareJdbc tenantJdbc;
    private final ConversationRepository conversations;

    public record Correction(String evidence, String understood, String blocker) {
    }

    public record Understanding(int version, @JsonProperty("source_message_id") UUID sourceMessageId,
                                Correction correction) {
    }

    public record Snapshot(UUID sessionId, Understanding understanding) {
        public int version() {
            return understanding == null ? 0 : understanding.version();
        }
    }

    public FormalNodeMemory(TenantAwareJdbc tenantJdbc, ConversationRepository conversations) {
        this.tenantJdbc = tenantJdbc;
        this.conversations = conversations;
    }

    public Snapshot read(UUID owner, UUID conversation, UUID term) {
        if (conversation == null) return new Snapshot(null, null);
        try {
            UUID session = conversations.studyState(owner, conversation)
                    .map(ConversationRepository.StudyState::sessionId).orElse(null);
            if (session == null) return new Snapshot(null, null);
            var understanding = tenantJdbc.readInTenant(owner, jdbc -> jdbc.query("""
                    select version, source_message_id, evidence, understood, blocker
                    from app.formal_node_understanding
                    where owner_id = ? and conversation_id = ? and session_id = ? and term_id = ?
                    order by version desc limit 1
                    """, (rs, i) -> new Understanding(rs.getInt(1), rs.getObject(2, UUID.class),
                    new Correction(rs.getString(3), rs.getString(4), rs.getString(5))),
                    owner, conversation, session, term).stream().findFirst().orElse(null));
            return new Snapshot(session, understanding);
        } catch (DataAccessException e) {
            log.warn("正式节点理解记录读取失败：{}", e.getClass().getSimpleName());
            return new Snapshot(null, null);
        }
    }

    public boolean save(UUID owner, UUID conversation, UUID term, Snapshot snapshot, UUID source,
                        String question, Correction correction) {
        if (snapshot.sessionId() == null || source == null || correction == null
                || correction.evidence() == null || correction.blocker() == null) return false;
        String quote = correction.evidence().strip();
        String blocker = correction.blocker().strip();
        if (quote.length() < 2 || !question.contains(quote) || blocker.isBlank()) return false;
        try {
            return tenantJdbc.inTenant(owner, jdbc -> jdbc.update("""
                    insert into app.formal_node_understanding
                        (owner_id, conversation_id, session_id, term_id, version, source_message_id,
                         evidence, understood, blocker)
                    select c.owner_id, c.id, c.current_session_id, ?, ?, m.id, ?, ?, ?
                    from app.conversations c
                    join app.conversation_messages m on m.conversation_id = c.id and m.owner_id = c.owner_id
                    where c.owner_id = ? and c.id = ? and c.current_session_id = ? and m.id = ? and m.role = 'you'
                      and btrim(regexp_replace(m.content, '^(问|复述)[：:][[:space:]]*', '')) = ?
                      and not exists (
                          select 1 from app.formal_node_understanding u
                          join app.conversation_messages prior on prior.id = u.source_message_id
                          where u.owner_id = c.owner_id and u.conversation_id = c.id
                            and u.session_id = c.current_session_id and u.term_id = ?
                            and (prior.created_at, prior.id) >= (m.created_at, m.id)
                      )
                    on conflict do nothing
                    """, term, snapshot.version() + 1, quote,
                    correction.understood() == null ? "" : correction.understood(), blocker,
                    owner, conversation, snapshot.sessionId(), source, question.strip(), term)) == 1;
        } catch (DataAccessException e) {
            log.warn("正式节点理解记录保存失败：{}", e.getClass().getSimpleName());
            return false;
        }
    }
}
