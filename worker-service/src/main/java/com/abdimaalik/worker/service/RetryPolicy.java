package com.abdimaalik.worker.service;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * One delay per retry, in increasing order. Three delays mean four attempts in total.
 *
 * @param delays the wait before each retry
 */
@ConfigurationProperties("worker.retry")
public record RetryPolicy(List<Duration> delays) {

    public RetryPolicy {
        delays = List.copyOf(delays);
        for (int i = 1; i < delays.size(); i++) {
            if (delays.get(i).compareTo(delays.get(i - 1)) <= 0) {
                throw new IllegalArgumentException("worker.retry.delays must increase: " + delays);
            }
        }
    }

    public int maxAttempts() {
        return delays.size() + 1;
    }

    /**
     * @param failedAttempt the attempt that just failed, starting at 1
     * @param retryAfter    the minimum wait the provider asked for
     * @return the delay before the next attempt, or empty if attempts are used up
     */
    public Optional<Duration> delayAfter(int failedAttempt, Duration retryAfter) {
        if (failedAttempt >= maxAttempts()) {
            return Optional.empty();
        }
        // If the provider asked for a longer wait than this step, move up to the first step that covers it.
        return Optional.of(delays.stream().skip(failedAttempt - 1L)
                .filter(d -> d.compareTo(retryAfter) >= 0)
                .findFirst()
                .orElse(delays.get(delays.size() - 1)));
    }
}
