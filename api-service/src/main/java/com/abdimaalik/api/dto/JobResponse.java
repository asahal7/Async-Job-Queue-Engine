package com.abdimaalik.api.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.abdimaalik.api.domain.InvoiceResult;
import com.abdimaalik.api.domain.Job;
import com.abdimaalik.api.domain.JobStatus;
import com.abdimaalik.api.domain.JobType;

/** Public view of a job. The entity itself is never serialized, so internal columns do not leak out. */
public record JobResponse(
        UUID jobId,
        JobType type,
        JobStatus status,
        int attempts,
        String lastError,
        InvoiceResult result,
        List<String> reviewReasons,
        Instant createdAt,
        Instant updatedAt) {

    public static JobResponse from(Job job) {
        return new JobResponse(job.getId(), job.getType(), job.getStatus(), job.getAttempts(),
                job.getLastError(), job.getResult(), job.getReviewReasons(), job.getCreatedAt(), job.getUpdatedAt());
    }
}
