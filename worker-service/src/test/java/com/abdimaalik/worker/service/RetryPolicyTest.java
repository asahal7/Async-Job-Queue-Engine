package com.abdimaalik.worker.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;

class RetryPolicyTest {

    private static final Duration S5 = Duration.ofSeconds(5);
    private static final Duration S30 = Duration.ofSeconds(30);
    private static final Duration M2 = Duration.ofMinutes(2);

    private final RetryPolicy policy = new RetryPolicy(List.of(S5, S30, M2));

    @Test
    void delaysGrowWithEachAttemptAndThenStop() {
        assertThat(policy.maxAttempts()).isEqualTo(4);
        assertThat(policy.delayAfter(1, Duration.ZERO)).contains(S5);
        assertThat(policy.delayAfter(2, Duration.ZERO)).contains(S30);
        assertThat(policy.delayAfter(3, Duration.ZERO)).contains(M2);
        assertThat(policy.delayAfter(4, Duration.ZERO)).isEmpty();
    }

    @Test
    void honoursALongerWaitRequestedByTheProvider() {
        assertThat(policy.delayAfter(1, Duration.ofSeconds(12))).contains(S30);
        assertThat(policy.delayAfter(1, Duration.ofHours(1))).as("capped at the longest delay").contains(M2);
    }

    @Test
    void neverGoesBackToAShorterDelay() {
        assertThat(policy.delayAfter(3, Duration.ofSeconds(1))).contains(M2);
    }

    @Test
    void rejectsDelaysThatDoNotIncrease() {
        assertThatThrownBy(() -> new RetryPolicy(List.of(S30, S5))).isInstanceOf(IllegalArgumentException.class);
    }
}
