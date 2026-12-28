package com.abdimaalik.api.outbox;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class OutboxRepository {

    public record OutboxRow(long id, UUID jobId) {
    }

    private final JdbcTemplate jdbc;

    public OutboxRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Must be called inside the transaction that creates or changes the job. */
    public void add(UUID jobId) {
        jdbc.update("INSERT INTO outbox (job_id) VALUES (?)", jobId);
    }

    /** SKIP LOCKED lets several API instances publish side by side without sending the same row twice. */
    List<OutboxRow> lockUnpublished(int limit) {
        return jdbc.query("""
                SELECT id, job_id FROM outbox
                 WHERE published_at IS NULL
                 ORDER BY id LIMIT ?
                   FOR UPDATE SKIP LOCKED""",
                (rs, n) -> new OutboxRow(rs.getLong("id"), rs.getObject("job_id", UUID.class)), limit);
    }

    void markPublished(Collection<Long> ids) {
        jdbc.batchUpdate("""
                UPDATE outbox SET published_at = now(), publish_attempts = publish_attempts + 1, last_error = NULL
                 WHERE id = ?""", ids.stream().map(id -> new Object[] {id}).toList());
    }

    void markFailed(Collection<Long> ids, String error) {
        jdbc.batchUpdate("UPDATE outbox SET publish_attempts = publish_attempts + 1, last_error = ? WHERE id = ?",
                ids.stream().map(id -> new Object[] {error, id}).toList());
    }

    int deletePublishedOlderThanDays(int days) {
        return jdbc.update("DELETE FROM outbox WHERE published_at < now() - make_interval(days => ?)", days);
    }
}
