package com.notesagent.chat;

import com.notesagent.auth.AccountModelKeys;
import com.notesagent.tenant.TenantAwareJdbc;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
@ConditionalOnProperty(name = {"agent.enabled", "profile-graph.enabled"}, havingValue = "true")
public class ProfileGraphWorker {
    private static final Logger log = LoggerFactory.getLogger(ProfileGraphWorker.class);
    private record Job(UUID owner, UUID revision, UUID lease, int attempts) {}
    private record Result(boolean pending) {}

    private final JdbcTemplate jdbc;
    private final TenantAwareJdbc tenant;
    private final UserMemory memory;
    private final RestClient agent;
    private final AccountModelKeys accountKeys;

    public ProfileGraphWorker(JdbcTemplate jdbc, TenantAwareJdbc tenant, UserMemory memory, AccountModelKeys accountKeys,
                              @Value("${agent.base-url}") String baseUrl,
                              @Value("${TEACHING_SCENE_TOKEN:}") String token) {
        this.jdbc = jdbc;
        this.tenant = tenant;
        this.memory = memory;
        this.accountKeys = accountKeys;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(110));
        agent = RestClient.builder().baseUrl(baseUrl).requestFactory(factory)
                .defaultHeaders(headers -> headers.setBearerAuth(token)).build();
    }

    @Scheduled(fixedDelay = 2000, scheduler = "profileGraphScheduler")
    public void poll() {
        jdbc.query("select * from app.claim_profile_graph()", (row, index) -> new Job(
                row.getObject("owner_id", UUID.class), row.getObject("revision", UUID.class),
                row.getObject("lease_id", UUID.class), row.getInt("attempts")))
                .stream().findFirst().ifPresent(this::sync);
    }

    private void sync(Job job) {
        try {
            var result = agent.post().uri("/internal/profile-graph/sync")
                    .header("X-Owner-Id", job.owner().toString())
                    .headers(headers -> accountKeys.forwardForGraphCleanup(headers, job.owner()))
                    .body(Map.of("entries", memory.graphContext(job.owner())))
                    .retrieve().body(Result.class);
            if (result == null) throw new IllegalStateException("Missing graph synchronization result");
            finish(job, result.pending(), 0);
        } catch (RuntimeException error) {
            log.warn("画像证据同步将重试，错误类型 {}", error.getClass().getSimpleName());
            finish(job, true, Math.min(3600, 10L << Math.min(job.attempts(), 9)));
        }
    }

    private void finish(Job job, boolean pending, long delay) {
        tenant.inTenant(job.owner(), sql -> {
            if (!pending) {
                sql.update("delete from app.profile_graph_jobs where owner_id = ? and lease_id = ? and revision = ?",
                        job.owner(), job.lease(), job.revision());
            }
            sql.update("""
                    update app.profile_graph_jobs set lease_id = null, lease_until = null,
                        next_attempt = case when revision = ? then clock_timestamp() + ? * interval '1 second'
                            else next_attempt end,
                        attempts = case when revision = ? and ? = 0 then 0 else attempts end
                    where owner_id = ? and lease_id = ?
                    """, job.revision(), delay, job.revision(), delay, job.owner(), job.lease());
            return null;
        });
    }
}
