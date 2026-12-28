package com.abdimaalik.api.outbox;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Safety net for jobs whose message is gone, for example because a long database outage used up the
 * broker's delivery limit. A job that has not changed for {@code jobs.stale-after} gets a new message.
 *
 * Re-queuing a job that was only waiting in a long queue is harmless: the extra message is a duplicate
 * and the worker skips it. Attempts are not reset, so this cannot turn into an endless loop.
 */
@Component
public class StaleJobSweeper {

    private static final Logger log = LoggerFactory.getLogger(StaleJobSweeper.class);

    private final JdbcTemplate jdbc;
    private final long staleAfterSeconds;

    public StaleJobSweeper(JdbcTemplate jdbc, @Value("${jobs.stale-after-seconds:900}") long staleAfterSeconds) {
        this.jdbc = jdbc;
        this.staleAfterSeconds = staleAfterSeconds;
    }

    /** One statement, so re-queuing the job and writing its outbox row cannot be separated. */
    @Scheduled(fixedDelayString = "${jobs.sweep-interval-ms:60000}")
    public int requeueStaleJobs() {
        int requeued = jdbc.update("""
                WITH stale AS (
                    UPDATE jobs SET status = 'PENDING', claim_token = claim_token + 1, updated_at = now()
                     WHERE status IN ('PENDING', 'PROCESSING')
                       AND updated_at < now() - make_interval(secs => ?)
                       AND NOT EXISTS (SELECT 1 FROM outbox o WHERE o.job_id = jobs.id AND o.published_at IS NULL)
                    RETURNING id)
                INSERT INTO outbox (job_id) SELECT id FROM stale""", staleAfterSeconds);
        if (requeued > 0) {
            log.warn("Re-queued {} stale jobs", requeued);
        }
        return requeued;
    }
}
