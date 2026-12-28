package com.abdimaalik.worker.extraction;

import java.time.Duration;

/**
 * Spaces requests evenly so this worker stays under a requests-per-minute limit instead of running into it.
 * It only knows about its own JVM: with several workers, divide the limit between them.
 */
class RequestPacer {

    private final long intervalNanos;
    private long nextSlot = System.nanoTime();

    RequestPacer(int requestsPerMinute) {
        this.intervalNanos = Duration.ofMinutes(1).toNanos() / requestsPerMinute;
    }

    void awaitTurn() throws InterruptedException {
        long wait;
        synchronized (this) {
            long now = System.nanoTime();
            long slot = nextSlot - now > 0 ? nextSlot : now;
            nextSlot = slot + intervalNanos;
            wait = slot - now;
        }
        if (wait > 0) {
            Thread.sleep(Duration.ofNanos(wait));
        }
    }
}
