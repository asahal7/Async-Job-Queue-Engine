package com.abdimaalik.api.exception;

import java.util.UUID;

import com.abdimaalik.api.domain.JobStatus;

public class JobNotRetryableException extends RuntimeException {
    public JobNotRetryableException(UUID jobId, JobStatus status) {
        super("Only FAILED jobs can be retried; job " + jobId + " is " + status);
    }
}
