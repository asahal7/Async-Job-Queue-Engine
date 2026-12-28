package com.abdimaalik.worker;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import com.abdimaalik.worker.domain.Job;
import com.abdimaalik.worker.domain.JobStatus;
import com.abdimaalik.worker.repository.JobRepository;
import com.abdimaalik.worker.store.ClaimedJob;
import com.abdimaalik.worker.store.JobStore;
import com.abdimaalik.worker.validation.ValidationResult;

@SpringBootTest
@Import(FakeExtractor.Config.class)
class JobStoreIntegrationTest extends ContainersBase {

    private static final ValidationResult OK = new ValidationResult(null, List.of());

    @Autowired JobStore store;
    @Autowired JobRepository jobs;

    private final UUID id = UUID.randomUUID();

    @BeforeEach
    void insertPendingJob() {
        jobs.save(new Job(id, "INVOICE_EXTRACTION", "text", JobStatus.PENDING, Instant.now()));
    }

    @Test
    void onlyOneOfManyConcurrentClaimsWins() throws Exception {
        int workers = 50;
        CountDownLatch gate = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        List<Future<Optional<ClaimedJob>>> claims = new ArrayList<>();
        for (int i = 0; i < workers; i++) {
            claims.add(pool.submit(() -> {
                gate.await();
                return store.claim(id, false);
            }));
        }
        gate.countDown();
        int winners = 0;
        for (Future<Optional<ClaimedJob>> claim : claims) {
            winners += claim.get().isPresent() ? 1 : 0;
        }
        pool.shutdown();
        assertThat(winners).isEqualTo(1);
    }

    /** Both claims see status PROCESSING, so only the token can tell the current owner from the old one. */
    @Test
    void oldOwnerCannotWriteWhileTheNewOwnerIsStillWorking() {
        ClaimedJob old = store.claim(id, false).orElseThrow();
        ClaimedJob current = store.claim(id, true).orElseThrow();

        assertThat(store.fail(old, "late")).isFalse();
        assertThat(store.releaseForRetry(old, "late")).isFalse();
        assertThat(store.saveResult(old, OK, "{}")).isFalse();
        assertThat(jobs.findById(id).orElseThrow().getStatus()).isEqualTo(JobStatus.PROCESSING);

        assertThat(store.saveResult(current, OK, "{}")).isTrue();
    }
}
