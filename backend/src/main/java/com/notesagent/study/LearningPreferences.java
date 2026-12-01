package com.notesagent.study;

import com.notesagent.tenant.TenantAwareJdbc;
import jakarta.validation.constraints.Size;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Repository;

public record LearningPreferences(@Size(max = 300) String structure, @Size(max = 300) String examples,
                                  @Size(max = 300) String pace) {
    public LearningPreferences {
        structure = structure == null ? "" : structure.strip();
        examples = examples == null ? "" : examples.strip();
        pace = pace == null ? "" : pace.strip();
    }

    @Repository
    public static class Store {
        private static final Logger log = LoggerFactory.getLogger(Store.class);
        private final TenantAwareJdbc jdbc;

        public Store(TenantAwareJdbc jdbc) {
            this.jdbc = jdbc;
        }

        public LearningPreferences read(UUID owner) {
            return jdbc.readInTenant(owner, sql -> sql.query("""
                    select structure, examples, pace from app.learning_preferences where owner_id = ?
                    """, (rs, i) -> new LearningPreferences(rs.getString(1), rs.getString(2), rs.getString(3)),
                    owner).stream().findFirst().orElseGet(() -> new LearningPreferences("", "", "")));
        }

        public LearningPreferences save(UUID owner, LearningPreferences value) {
            jdbc.inTenant(owner, sql -> sql.update("""
                    insert into app.learning_preferences (owner_id, structure, examples, pace) values (?, ?, ?, ?)
                    on conflict (owner_id) do update set
                        structure = excluded.structure, examples = excluded.examples, pace = excluded.pace
                    """, owner, value.structure(), value.examples(), value.pace()));
            return value;
        }

        public void addTo(UUID owner, Map<String, Object> context) {
            try {
                LearningPreferences p = read(owner);
                if (!p.structure().isEmpty() || !p.examples().isEmpty() || !p.pace().isEmpty()) {
                    context.put("learning_preferences", p);
                }
            } catch (DataAccessException e) {
                log.warn("学习偏好读取失败：{}", e.getClass().getSimpleName());
            }
        }
    }
}
