package com.notesagent.study;

import com.notesagent.tenant.TenantAwareJdbc;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Repository;

@Repository
public class PrerequisiteReturnPoints {
    private static final Logger log = LoggerFactory.getLogger(PrerequisiteReturnPoints.class);
    private static final Pattern STEP = Pattern.compile("第\\s*([1-6一二三四五六])\\s*步");
    private final TenantAwareJdbc jdbc;

    public record Point(UUID id, String question, Integer stepNumber, String prerequisite) {
        public static Point open(String question, String prerequisite) {
            var match = STEP.matcher(question);
            Integer step = match.find()
                    ? ("123456一二三四五六".indexOf(match.group(1)) % 6) + 1 : null;
            return new Point(UUID.randomUUID(), question, step, prerequisite);
        }
    }

    public PrerequisiteReturnPoints(TenantAwareJdbc jdbc) {
        this.jdbc = jdbc;
    }

    public Point read(UUID owner, UUID conversation, UUID session, UUID term) {
        if (session == null) return null;
        try {
            return jdbc.readInTenant(owner, sql -> sql.query("""
                    select id, question, step_number, prerequisite from app.prerequisite_return_points
                    where owner_id = ? and conversation_id = ? and session_id = ? and term_id = ?
                    """, (rs, i) -> new Point(rs.getObject(1, UUID.class), rs.getString(2),
                    rs.getObject(3, Integer.class), rs.getString(4)), owner, conversation, session, term)
                    .stream().findFirst().orElse(null));
        } catch (DataAccessException e) {
            log.warn("补课返回点读取失败：{}", e.getClass().getSimpleName());
            return null;
        }
    }

    public boolean save(UUID owner, UUID conversation, UUID session, UUID term, Point point) {
        if (session == null) return false;
        try {
            return jdbc.inTenant(owner, sql -> sql.update("""
                    insert into app.prerequisite_return_points
                        (owner_id, conversation_id, session_id, term_id, id, question, step_number, prerequisite)
                    select owner_id, id, current_session_id, ?, ?, ?, ?, ? from app.conversations
                    where owner_id = ? and id = ? and current_session_id = ?
                    on conflict do nothing
                    """, term, point.id(), point.question(), point.stepNumber(), point.prerequisite(),
                    owner, conversation, session)) == 1;
        } catch (DataAccessException e) {
            log.warn("补课返回点保存失败：{}", e.getClass().getSimpleName());
            return false;
        }
    }

    public boolean clear(UUID owner, UUID conversation, UUID session, UUID term, Point point) {
        try {
            return jdbc.inTenant(owner, sql -> sql.update("""
                    delete from app.prerequisite_return_points
                    where owner_id = ? and conversation_id = ? and session_id = ? and term_id = ? and id = ?
                    """, owner, conversation, session, term, point.id())) == 1;
        } catch (DataAccessException e) {
            log.warn("补课返回点清理失败：{}", e.getClass().getSimpleName());
            return false;
        }
    }
}
