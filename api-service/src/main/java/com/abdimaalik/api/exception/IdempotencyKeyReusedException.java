package com.abdimaalik.api.exception;

/** The same Idempotency-Key was sent earlier with a different request body. */
public class IdempotencyKeyReusedException extends RuntimeException {
    public IdempotencyKeyReusedException() {
        super("This Idempotency-Key was already used with a different request body");
    }
}
