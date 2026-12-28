package com.abdimaalik.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import com.abdimaalik.worker.config.RabbitConfig;
import com.abdimaalik.worker.domain.Job;
import com.abdimaalik.worker.domain.JobStatus;
import com.abdimaalik.worker.dto.JobMessage;
import com.abdimaalik.worker.extraction.PermanentExtractionException;
import com.abdimaalik.worker.extraction.TransientExtractionException;
import com.abdimaalik.worker.repository.JobRepository;

/**
 * Load test with a fake extractor: 1,000 jobs submitted at once, every message published twice, drained by
 * 100 competing consumers. 10% of jobs fail permanently and 10% need one retry. Checks that nothing is lost
 * or stuck and that the extractor is called exactly as often as each job needs.
 */
@SpringBootTest(properties = {
        "spring.rabbitmq.listener.simple.concurrency=100",
        "worker.retry.delays=1s,2s,3s"
})
@Import(FakeExtractor.Config.class)
class JobQueueConcurrencyTest extends ContainersBase {

    static final int JOBS = 1_000;
    static final int COPIES = 2;
    static final int PRODUCERS = 32;
    static final int CONSUMERS = 100;
    static final long FAKE_LATENCY_MS = 800;   // close to one real Gemini call

    @Autowired FakeExtractor extractor;
    @Autowired JobRepository jobs;
    @Autowired RabbitTemplate rabbit;
    @Autowired AmqpAdmin admin;
    @Autowired JdbcTemplate jdbc;

    private record Expected(String text, JobStatus status, int calls) {
    }

    @Test
    void everyJobIsProcessedExactlyAsOftenAsNeeded() throws Exception {
        jdbc.update("DELETE FROM jobs");
        admin.purgeQueue(RabbitConfig.DEAD_LETTER_QUEUE);

        Map<UUID, Expected> expected = new ConcurrentHashMap<>();
        AtomicInteger submitErrors = new AtomicInteger();
        CountDownLatch gate = new CountDownLatch(1);
        ExecutorService producers = Executors.newFixedThreadPool(PRODUCERS);
        for (int i = 0; i < JOBS; i++) {
            int kind = i % 10;
            producers.submit(() -> {
                try {
                    gate.await();
                    UUID id = UUID.randomUUID();
                    expected.put(id, script(id, kind));
                    jobs.save(new Job(id, "INVOICE_EXTRACTION", expected.get(id).text(), JobStatus.PENDING, Instant.now()));
                    for (int copy = 0; copy < COPIES; copy++) {
                        rabbit.convertAndSend(RabbitConfig.JOBS_EXCHANGE, RabbitConfig.EXTRACT_ROUTING_KEY, new JobMessage(id));
                    }
                } catch (Exception e) {
                    submitErrors.incrementAndGet();
                }
            });
        }

        long start = System.nanoTime();
        gate.countDown();
        producers.shutdown();
        assertThat(producers.awaitTermination(2, TimeUnit.MINUTES)).isTrue();
        await().atMost(Duration.ofMinutes(3)).pollInterval(Duration.ofMillis(100)).until(() -> finishedJobs() == JOBS);
        double seconds = (System.nanoTime() - start) / 1e9;
        await().atMost(Duration.ofSeconds(20)).until(() ->
                admin.getQueueInfo(RabbitConfig.JOB_QUEUE).getMessageCount() == 0 && deadLetters() >= JOBS / 10);
        Thread.sleep(1_500); // let late retry messages and duplicates arrive, in case one would do extra work

        long wrongState = 0;
        long missingCalls = 0;
        long extraCalls = 0;
        long totalCalls = 0;
        Map<UUID, Job> stored = new ConcurrentHashMap<>();
        jobs.findAll().forEach(j -> stored.put(j.getId(), j));
        for (Map.Entry<UUID, Expected> e : expected.entrySet()) {
            Job job = stored.get(e.getKey());
            int calls = extractor.callCount(e.getValue().text());
            totalCalls += calls;
            wrongState += job == null || job.getStatus() != e.getValue().status() ? 1 : 0;
            missingCalls += Math.max(0, e.getValue().calls() - calls);
            extraCalls += Math.max(0, calls - e.getValue().calls());
        }
        long neededCalls = expected.values().stream().mapToLong(Expected::calls).sum();
        double ceiling = CONSUMERS * 1000.0 / FAKE_LATENCY_MS;

        System.out.printf("""

                ================= Load test (fake extractor, %d ms latency) =================
                Jobs / messages published   : %,d / %,d
                Producers / consumers       : %d / %d
                Lost or in the wrong state  : %d
                Extractor calls             : %,d (needed %,d, missing %d, duplicate %d)
                Dead-lettered               : %d
                Time to finish all jobs     : %.2f s
                Throughput                  : %.1f jobs/s, %.1f calls/s (ceiling %.0f calls/s)
                =============================================================================
                %n""", FAKE_LATENCY_MS, JOBS, JOBS * COPIES, PRODUCERS, CONSUMERS, wrongState,
                totalCalls, neededCalls, missingCalls, extraCalls, deadLetters(),
                seconds, JOBS / seconds, totalCalls / seconds, ceiling);

        assertThat(submitErrors.get()).isZero();
        assertThat(stored).hasSize(JOBS);
        assertThat(wrongState).as("lost jobs or wrong final state").isZero();
        assertThat(missingCalls).as("missing extractor calls").isZero();
        assertThat(extraCalls).as("duplicate extractor calls").isZero();
        assertThat(deadLetters()).as("dead-lettered messages").isEqualTo(JOBS / 10);
    }

    private Expected script(UUID id, int kind) {
        String text = TestInvoices.textFor(id);
        FakeExtractor.Step ok = () -> {
            Thread.sleep(FAKE_LATENCY_MS);
            return TestInvoices.valid();
        };
        return switch (kind) {
            case 0 -> {
                extractor.script(text, () -> {
                    Thread.sleep(FAKE_LATENCY_MS);
                    throw new PermanentExtractionException("HTTP 400");
                });
                yield new Expected(text, JobStatus.FAILED, 1);
            }
            case 1 -> {
                extractor.script(text, () -> {
                    Thread.sleep(FAKE_LATENCY_MS);
                    throw new TransientExtractionException("HTTP 503");
                }, ok);
                yield new Expected(text, JobStatus.COMPLETED, 2);
            }
            default -> {
                extractor.script(text, ok);
                yield new Expected(text, JobStatus.COMPLETED, 1);
            }
        };
    }

    private int finishedJobs() {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM jobs WHERE status NOT IN ('PENDING', 'PROCESSING')", Integer.class);
    }

    private int deadLetters() {
        return admin.getQueueInfo(RabbitConfig.DEAD_LETTER_QUEUE).getMessageCount();
    }
}
