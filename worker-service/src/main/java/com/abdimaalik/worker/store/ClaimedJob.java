package com.abdimaalik.worker.store;

import java.util.UUID;

/**
 * Proof that this worker owns the job for one attempt.
 *
 * @param token   fencing token; outcomes are only accepted while it is the job's current token
 * @param attempt 1 for the first try since the job was submitted or manually retried
 */
public record ClaimedJob(UUID id, long token, int attempt, String inputText) {
}
