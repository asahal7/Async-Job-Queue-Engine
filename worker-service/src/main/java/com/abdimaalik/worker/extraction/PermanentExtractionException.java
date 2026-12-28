package com.abdimaalik.worker.extraction;

/** A failure that would happen again on every retry. */
public class PermanentExtractionException extends RuntimeException {
    public PermanentExtractionException(String message) {
        super(message);
    }
}
