package com.abdimaalik.worker.store;

import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Every job state change the worker makes. Each one is a single conditional UPDATE, so PostgreSQL
 * decides the winner when several workers act on one job at the same time.
 */
@Repository
public class JobStore {

    private final JdbcTemplate jdbc;

    public JobStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Atomically claims a job: PENDING -> PROCESSING. With {@code takeOver}, a job already in PROCESSING
     * can be claimed as well; its previous owner is fenced off because the token moves on.
     *
     * @return empty if someone else owns the job, it is finished, or it does not exist
     */
    public Optional<ClaimedJob> claim(UUID id, boolean takeOver) {
        return jdbc.query("""
                UPDATE jobs
                   SET status = 'PROCESSING', attempts = attempts + 1, claim_token = claim_token + 1, updated_at = now()
                 WHERE id = ? AND (status = 'PENDING' OR (? AND status = 'PROCESSING'))
                RETURNING claim_token, attempts, input_text""",
                (rs, n) -> new ClaimedJob(id, rs.getLong("claim_token"), rs.getInt("attempts"), rs.getString("input_text")),
                id, takeOver).stream().findFirst();
    }

    public boolean complete(ClaimedJob job) {
        return finishAttempt(job, "COMPLETED", null);
    }

    /** Back to PENDING; the delayed retry message will claim it again. */
    public boolean releaseForRetry(ClaimedJob job, String error) {
        return finishAttempt(job, "PENDING", error);
    }

    public boolean fail(ClaimedJob job, String error) {
        return finishAttempt(job, "FAILED", error);
    }

    /** @return false if this worker no longer owns the job; its outcome must then be thrown away */
    private boolean finishAttempt(ClaimedJob job, String status, String error) {
        return jdbc.update("""
                UPDATE jobs SET status = ?, last_error = ?, updated_at = now()
                 WHERE id = ? AND status = 'PROCESSING' AND claim_token = ?""",
                status, error, job.id(), job.token()) == 1;
    }
}
