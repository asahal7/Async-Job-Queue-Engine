package com.abdimaalik.worker;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.abdimaalik.worker.config.RabbitConfig;
import com.abdimaalik.worker.domain.Job;
import com.abdimaalik.worker.domain.JobStatus;
import com.abdimaalik.worker.dto.JobMessage;
import com.abdimaalik.worker.repository.JobRepository;
import com.abdimaalik.worker.service.JobProcessingService;

/**
 * End-to-end reliability test: real worker Spring context, real PostgreSQL and RabbitMQ (Testcontainers).
 *
 * Many producer threads submit jobs at once, exactly as api-service's JobService.submitJob does
 * (persist a PENDING row, then publish a JobMessage), and then publish every message a second time to
 * simulate duplicate delivery. The two copies sit next to each other in the queue, so they reach two
 * of the 100 competing consumers at almost the same moment. The test checks that no job was lost or
 * stuck, that each ended in the right terminal state, and that each job's work ran exactly once.
 */
// @Testcontainers is declared first so its afterAll runs last: the Spring context (and its 100 consumers)
// is closed by @DirtiesContext before the containers are stopped, avoiding reconnect noise on shutdown.
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {
        // api-service owns the schema; apply its Flyway migrations so Hibernate validates against the real thing.
        "spring.flyway.enabled=true",
        "spring.flyway.locations=filesystem:../api-service/src/main/resources/db/migration"
})
@DirtiesContext
class JobQueueConcurrencyTest {

    static final int JOBS = 1_000;
    static final int COPIES_PER_JOB = 2;              // each message is published twice
    static final int PRODUCER_THREADS = 32;
    static final int CONSUMERS = 100;
    static final int FAIL_EVERY = 10;                 // every 10th job carries the "FAIL" payload
    static final long SIMULATED_WORK_MS = 3_000;      // fixed sleep in JobProcessingService.simulateWork
    static final Duration DRAIN_TIMEOUT = Duration.ofMinutes(3);
    static final String LOAD_TEST_TYPE = "load-test";

    /** jobId -> number of messages the worker received for it. */
    static final Map<UUID, AtomicInteger> DELIVERIES = new ConcurrentHashMap<>();
    /** jobId -> number of times the job's actual work (simulateWork) ran. */
    static final Map<UUID, AtomicInteger> EXECUTIONS = new ConcurrentHashMap<>();

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Container
    @ServiceConnection
    static RabbitMQContainer rabbit = new RabbitMQContainer("rabbitmq:3-management");

    @TestConfiguration
    static class LoadTestConfig {

        /** Scale the listener out to many competing consumers; prefetch=1 for fair dispatch. */
        @Bean
        static BeanPostProcessor competingConsumers() {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessBeforeInitialization(Object bean, String beanName) {
                    if (bean instanceof SimpleRabbitListenerContainerFactory factory) {
                        factory.setConcurrentConsumers(CONSUMERS);
                        factory.setPrefetchCount(1);
                    }
                    return bean;
                }
            };
        }

        /** Delegates to the real processing logic, only counting deliveries and executions per job. */
        @Bean
        @Primary
        JobProcessingService countingJobProcessingService(JobRepository jobRepository) {
            return new JobProcessingService(jobRepository) {
                @Override
                public void process(JobMessage message, boolean redelivered) {
                    increment(DELIVERIES, message.getJobId());
                    super.process(message, redelivered);
                }

                @Override
                protected void simulateWork(JobMessage message) throws InterruptedException {
                    increment(EXECUTIONS, message.getJobId());
                    super.simulateWork(message);
                }
            };
        }
    }

    @Autowired JobRepository jobRepository;
    @Autowired JobProcessingService jobProcessingService;
    @Autowired RabbitTemplate rabbitTemplate;
    @Autowired AmqpAdmin amqpAdmin;
    @Autowired JdbcTemplate jdbc;

    @Test
    void everyJobRunsExactlyOnceUnderConcurrentDuplicateDelivery() throws Exception {
        Map<UUID, JobStatus> expected = new ConcurrentHashMap<>();
        AtomicInteger submitErrors = new AtomicInteger();
        CountDownLatch startGate = new CountDownLatch(1);
        ExecutorService producers = Executors.newFixedThreadPool(PRODUCER_THREADS);

        for (int i = 0; i < JOBS; i++) {
            boolean shouldFail = i % FAIL_EVERY == 0;
            producers.submit(() -> {
                try {
                    startGate.await();
                    UUID id = UUID.randomUUID();
                    expected.put(id, shouldFail ? JobStatus.FAILED : JobStatus.COMPLETED);
                    submit(id, shouldFail ? "FAIL" : "payload-" + id);
                } catch (Exception e) {
                    submitErrors.incrementAndGet();
                }
            });
        }

        long start = System.nanoTime();
        startGate.countDown();
        producers.shutdown();
        assertThat(producers.awaitTermination(2, TimeUnit.MINUTES)).isTrue();
        long submitNanos = System.nanoTime() - start;

        awaitAllTerminal(start);
        long endToEndNanos = System.nanoTime() - start;
        awaitAllDelivered(expected.keySet(), start);
        int queueDepth = awaitQueueDrained();

        // ---- Verify invariants -------------------------------------------------------------
        Map<UUID, Job> stored = jobRepository.findAllById(expected.keySet()).stream()
                .collect(Collectors.toMap(Job::getId, Function.identity()));

        long lost = expected.keySet().stream().filter(id -> !stored.containsKey(id)).count();
        long stuck = stored.values().stream()
                .filter(j -> j.getStatus() == JobStatus.PENDING || j.getStatus() == JobStatus.PROCESSING)
                .count();
        long wrongState = expected.entrySet().stream()
                .filter(e -> stored.containsKey(e.getKey()))
                .filter(e -> !isCorrectTerminalState(stored.get(e.getKey()), e.getValue()))
                .count();
        long deliveries = sum(DELIVERIES, expected.keySet());
        long executions = sum(EXECUTIONS, expected.keySet());
        long neverExecuted = expected.keySet().stream().filter(id -> !EXECUTIONS.containsKey(id)).count();
        long duplicateExecutions = expected.keySet().stream()
                .mapToLong(id -> Math.max(0, count(EXECUTIONS, id) - 1))
                .sum();
        long duplicatesSkipped = deliveries - executions;
        long completed = count(stored.values(), JobStatus.COMPLETED);
        long failed = count(stored.values(), JobStatus.FAILED);
        long expectedFailed = expected.values().stream().filter(s -> s == JobStatus.FAILED).count();

        double submitSecs = submitNanos / 1e9;
        double e2eSecs = endToEndNanos / 1e9;
        double throughput = JOBS / e2eSecs;
        double ceiling = CONSUMERS * 1000.0 / SIMULATED_WORK_MS;

        System.out.printf("""

                ================= Async Job Queue: concurrency / reliability summary =================
                Jobs submitted              : %,d  (%d concurrent producer threads)
                Messages published          : %,d  (every job published %dx -> %,d duplicates)
                Worker consumers            : %d competing consumers, prefetch=1
                Submission throughput       : %,.0f jobs/s  (DB insert + %d publishes, %.2f s total)
                Terminal states             : %,d COMPLETED / %,d FAILED  (expected %,d / %,d)
                Lost / stuck / wrong state  : %d / %d / %d
                Deliveries / executions     : %,d / %,d
                Duplicates skipped          : %,d
                Duplicate executions        : %d
                Jobs never executed         : %d
                Messages left in queue      : %d
                Submit-to-terminal time     : %.2f s
                End-to-end throughput       : %.1f jobs/s  (ceiling %.1f jobs/s at %d ms simulated work -> %.0f%% efficiency)
                Submission errors           : %d
                ======================================================================================
                %n""",
                JOBS, PRODUCER_THREADS,
                JOBS * COPIES_PER_JOB, COPIES_PER_JOB, JOBS * (COPIES_PER_JOB - 1),
                CONSUMERS,
                JOBS / submitSecs, COPIES_PER_JOB, submitSecs,
                completed, failed, JOBS - expectedFailed, expectedFailed,
                lost, stuck, wrongState,
                deliveries, executions,
                duplicatesSkipped,
                duplicateExecutions,
                neverExecuted,
                queueDepth,
                e2eSecs,
                throughput, ceiling, SIMULATED_WORK_MS, 100 * throughput / ceiling,
                submitErrors.get());

        assertThat(submitErrors.get()).as("submission errors").isZero();
        assertThat(expected).hasSize(JOBS);
        assertThat(stored).as("rows in jobs table").hasSize(JOBS);
        assertThat(lost).as("lost jobs").isZero();
        assertThat(stuck).as("jobs stuck in PENDING/PROCESSING").isZero();
        assertThat(wrongState).as("jobs in the wrong terminal state").isZero();
        assertThat(deliveries).as("messages delivered to workers").isEqualTo((long) JOBS * COPIES_PER_JOB);
        assertThat(neverExecuted).as("jobs whose work never ran").isZero();
        assertThat(duplicateExecutions).as("jobs whose work ran more than once").isZero();
        assertThat(queueDepth).as("messages left in queue").isZero();
    }

    /**
     * Crash recovery: a job left in PROCESSING is skipped by an ordinary duplicate (a live worker may
     * still hold it) but taken over by a redelivered message (the worker holding it lost its connection).
     * Once the job is terminal, further redeliveries are skipped.
     */
    @Test
    void redeliveredMessageTakesOverJobStuckInProcessing() {
        UUID id = UUID.randomUUID();
        jobRepository.save(new Job(id, "takeover-test", "payload", JobStatus.PROCESSING, LocalDateTime.now()));
        JobMessage message = message(id, "takeover-test", "payload");

        jobProcessingService.process(message, false);
        assertThat(jobRepository.findById(id)).get().extracting(Job::getStatus).isEqualTo(JobStatus.PROCESSING);
        assertThat(count(EXECUTIONS, id)).as("executions after plain duplicate").isZero();

        jobProcessingService.process(message, true);
        Job afterTakeover = jobRepository.findById(id).orElseThrow();
        assertThat(afterTakeover.getStatus()).isEqualTo(JobStatus.COMPLETED);
        assertThat(count(EXECUTIONS, id)).as("executions after takeover").isEqualTo(1);

        jobProcessingService.process(message, true);
        Job afterLateRedelivery = jobRepository.findById(id).orElseThrow();
        assertThat(afterLateRedelivery.getStatus()).isEqualTo(JobStatus.COMPLETED);
        assertThat(afterLateRedelivery.getUpdatedAt()).isEqualTo(afterTakeover.getUpdatedAt());
        assertThat(count(EXECUTIONS, id)).as("executions after redelivery of completed job").isEqualTo(1);
    }

    /** Mirrors api-service JobService.submitJob (persist PENDING first, then publish), then re-publishes. */
    private void submit(UUID id, String payload) {
        jobRepository.save(new Job(id, LOAD_TEST_TYPE, payload, JobStatus.PENDING, LocalDateTime.now()));

        JobMessage message = message(id, LOAD_TEST_TYPE, payload);
        for (int copy = 0; copy < COPIES_PER_JOB; copy++) {
            rabbitTemplate.convertAndSend(RabbitConfig.JOB_QUEUE, message);
        }
    }

    private static JobMessage message(UUID id, String type, String payload) {
        JobMessage message = new JobMessage();
        message.setJobId(id);
        message.setType(type);
        message.setPayload(payload);
        return message;
    }

    private void awaitAllTerminal(long startNanos) throws InterruptedException {
        long deadline = startNanos + DRAIN_TIMEOUT.toNanos();
        while (System.nanoTime() < deadline) {
            Integer terminal = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM jobs WHERE type = ? AND status IN ('COMPLETED', 'FAILED')",
                    Integer.class, LOAD_TEST_TYPE);
            if (terminal != null && terminal >= JOBS) {
                return;
            }
            Thread.sleep(100);
        }
    }

    /** Duplicate copies can still be in flight after every job is terminal; wait for all of them. */
    private void awaitAllDelivered(Collection<UUID> ids, long startNanos) throws InterruptedException {
        long deadline = startNanos + DRAIN_TIMEOUT.toNanos();
        while (System.nanoTime() < deadline && sum(DELIVERIES, ids) < (long) JOBS * COPIES_PER_JOB) {
            Thread.sleep(100);
        }
    }

    private int awaitQueueDrained() throws InterruptedException {
        int depth = queueDepth();
        for (int i = 0; i < 50 && depth > 0; i++) {
            Thread.sleep(100);
            depth = queueDepth();
        }
        return depth;
    }

    private int queueDepth() {
        var info = amqpAdmin.getQueueInfo(RabbitConfig.JOB_QUEUE);
        return info == null ? -1 : info.getMessageCount();
    }

    private static boolean isCorrectTerminalState(Job job, JobStatus expected) {
        if (job.getStatus() != expected) {
            return false;
        }
        return expected == JobStatus.FAILED
                ? "Simulated job failure".equals(job.getErrorMessage())
                : job.getErrorMessage() == null;
    }

    private static void increment(Map<UUID, AtomicInteger> counts, UUID id) {
        counts.computeIfAbsent(id, k -> new AtomicInteger()).incrementAndGet();
    }

    private static long count(Map<UUID, AtomicInteger> counts, UUID id) {
        AtomicInteger c = counts.get(id);
        return c == null ? 0 : c.get();
    }

    private static long sum(Map<UUID, AtomicInteger> counts, Collection<UUID> ids) {
        return ids.stream().mapToLong(id -> count(counts, id)).sum();
    }

    private static long count(Collection<Job> jobs, JobStatus status) {
        return jobs.stream().filter(j -> j.getStatus() == status).count();
    }
}
