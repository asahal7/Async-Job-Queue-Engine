package com.abdimaalik.worker.repository;

import java.time.LocalDateTime;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import com.abdimaalik.worker.domain.Job;

public interface JobRepository extends JpaRepository<Job, UUID> {

    /**
     * Atomically claims a job for processing (compare-and-set on its status).
     * Succeeds only if the job is PENDING, or if it is PROCESSING and {@code takeOver} is true.
     * Because this is a single conditional UPDATE, at most one of several concurrent callers can win.
     *
     * @return 1 if this caller claimed the job, 0 otherwise
     */
    @Modifying
    @Transactional
    @Query("""
            UPDATE Job j
               SET j.status = com.abdimaalik.worker.domain.JobStatus.PROCESSING,
                   j.updatedAt = :now
             WHERE j.id = :id
               AND (j.status = com.abdimaalik.worker.domain.JobStatus.PENDING
                    OR (:takeOver = true AND j.status = com.abdimaalik.worker.domain.JobStatus.PROCESSING))
            """)
    int claim(@Param("id") UUID id, @Param("takeOver") boolean takeOver, @Param("now") LocalDateTime now);
}
