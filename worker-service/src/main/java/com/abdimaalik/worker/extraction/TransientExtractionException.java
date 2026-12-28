package com.abdimaalik.worker.extraction;

import java.time.Duration;

/** A temporary failure. {@code retryAfter} is the wait the provider asked for, or zero if it did not say. */
public class TransientExtractionException extends RuntimeException {

    private final Duration retryAfter;

    public TransientExtractionException(String message) {
        this(message, Duration.ZERO);
    }

    public TransientExtractionException(String message, Duration retryAfter) {
        super(message);
        this.retryAfter = retryAfter;
    }

    public Duration retryAfter() {
        return retryAfter;
    }
}
