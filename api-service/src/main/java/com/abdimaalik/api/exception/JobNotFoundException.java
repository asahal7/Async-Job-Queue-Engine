package com.abdimaalik.api.exception;

import java.util.UUID;

public class JobNotFoundException extends RuntimeException {
    public JobNotFoundException(UUID jobId) {
        super("No job with id " + jobId);
    }
}
