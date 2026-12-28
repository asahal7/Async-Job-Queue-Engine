package com.abdimaalik.worker.store;

import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.abdimaalik.worker.validation.ValidationResult;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Every job state change the worker makes. Each one is a single conditional UPDATE, so PostgreSQL
 * decides the winner when several workers act on one job at the same time.
 */
@Repository
public class JobStore {

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public JobStore(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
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

    /** COMPLETED if every check passed, otherwise NEEDS_REVIEW with the reasons. */
    public boolean saveResult(ClaimedJob job, ValidationResult validation, String rawOutput) {
        return jdbc.update("""
                UPDATE jobs SET status = ?, result = ?::jsonb, review_reasons = ?::jsonb, raw_output = ?,
                                last_error = NULL, updated_at = now()
                 WHERE id = ? AND status = 'PROCESSING' AND claim_token = ?""",
                validation.accepted() ? "COMPLETED" : "NEEDS_REVIEW",
                toJson(validation.invoice()),
                validation.accepted() ? null : toJson(validation.problems()),
                storable(rawOutput), job.id(), job.token()) == 1;
    }

    /** Back to PENDING; the delayed retry message will claim it again. */
    public boolean releaseForRetry(ClaimedJob job, String error) {
        return recordError(job, "PENDING", error);
    }

    public boolean fail(ClaimedJob job, String error) {
        return recordError(job, "FAILED", error);
    }

    /** @return false if this worker no longer owns the job; its outcome must then be thrown away */
    private boolean recordError(ClaimedJob job, String status, String error) {
        return jdbc.update("""
                UPDATE jobs SET status = ?, last_error = ?, updated_at = now()
                 WHERE id = ? AND status = 'PROCESSING' AND claim_token = ?""",
                status, storable(error), job.id(), job.token()) == 1;
    }

    private String toJson(Object value) {
        try {
            return value == null ? null : json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Model output and provider messages are untrusted; PostgreSQL text cannot hold NUL or broken surrogates. */
    private static String storable(String s) {
        return s == null ? null : s.replaceAll("[\\x00\\p{Cs}]", "\uFFFD");
    }
}
