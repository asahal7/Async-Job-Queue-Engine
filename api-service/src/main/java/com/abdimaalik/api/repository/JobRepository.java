package com.abdimaalik.api.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.abdimaalik.api.domain.Job;

public interface JobRepository extends JpaRepository<Job, UUID> {

    Optional<Job> findByIdempotencyKey(String idempotencyKey);

    /** FAILED -> PENDING with a fresh attempt budget. Returns 0 if the job is not FAILED (or does not exist). */
    @Modifying(clearAutomatically = true)
    @Query(nativeQuery = true, value = """
            UPDATE jobs SET status = 'PENDING', attempts = 0, updated_at = now()
             WHERE id = :id AND status = 'FAILED'""")
    int resetFailed(@Param("id") UUID id);
}
