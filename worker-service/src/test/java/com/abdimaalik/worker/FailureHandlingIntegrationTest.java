package com.abdimaalik.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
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
import com.abdimaalik.worker.service.JobProcessingService;

@SpringBootTest(properties = "worker.retry.delays=300ms,900ms,1500ms")
@Import(FakeExtractor.Config.class)
class FailureHandlingIntegrationTest extends ContainersBase {

    private static final int MAX_ATTEMPTS = 4;

    @Autowired FakeExtractor extractor;
    @Autowired JobRepository jobs;
    @Autowired JobProcessingService service;
    @Autowired RabbitTemplate rabbit;
    @Autowired AmqpAdmin admin;
    @Autowired JdbcTemplate jdbc;

    private final UUID id = UUID.randomUUID();
    private final String text = TestInvoices.textFor(id);

    @BeforeEach
    void emptyDeadLetterQueue() {
        admin.purgeQueue(RabbitConfig.DEAD_LETTER_QUEUE);
    }

    // ---- retries ---------------------------------------------------------------------------

    @Test
    void temporaryErrorsAreRetriedWithIncreasingDelays() {
        FakeExtractor.Step busy = () -> { throw new TransientExtractionException("HTTP 503"); };
        extractor.script(text, busy, busy, TestInvoices::valid);
        submit();

        Job job = awaitStatus(JobStatus.COMPLETED);
        assertThat(job.getAttempts()).isEqualTo(3);
        assertThat(job.getLastError()).isNull();

        List<Long> times = extractor.callTimes(text);
        assertThat(times).hasSize(3);
        assertThat(millisBetween(times, 0)).isBetween(300L, 900L);
        assertThat(millisBetween(times, 1)).isGreaterThanOrEqualTo(900L);
        assertThat(deadLetterCount()).isZero();
    }

    @Test
    void jobIsDeadLetteredWhenRetriesRunOut() {
        extractor.script(text, () -> { throw new TransientExtractionException("HTTP 429"); });
        submit();

        Job job = awaitStatus(JobStatus.FAILED);
        assertThat(job.getAttempts()).isEqualTo(MAX_ATTEMPTS);
        assertThat(job.getLastError()).contains("Gave up after 4 attempts").contains("HTTP 429");
        assertThat(extractor.callCount(text)).isEqualTo(MAX_ATTEMPTS);
        awaitDeadLetter();
    }

    @Test
    void permanentErrorIsNotRetried() {
        extractor.script(text, () -> { throw new PermanentExtractionException("HTTP 400"); });
        submit();

        Job job = awaitStatus(JobStatus.FAILED);
        awaitDeadLetter();
        assertThat(job.getAttempts()).isEqualTo(1);
        assertThat(job.getLastError()).isEqualTo("HTTP 400");
        assertThat(extractor.callCount(text)).isEqualTo(1);
    }

    @Test
    void aBugInOurCodeFailsTheJobInsteadOfLooping() {
        extractor.script(text, () -> { throw new NullPointerException(); });
        submit();

        assertThat(awaitStatus(JobStatus.FAILED).getLastError()).isEqualTo("NullPointerException");
        awaitDeadLetter();
        assertThat(extractor.callCount(text)).isEqualTo(1);
    }

    // ---- bad messages ----------------------------------------------------------------------

    @Test
    void messageForAnUnknownJobIsDeadLettered() {
        publish(id);
        awaitDeadLetter();
        assertQueueEmpty();
    }

    @Test
    void messageThatIsNotJsonIsDeadLettered() {
        publishRaw("not json");
        awaitDeadLetter();
        assertQueueEmpty();
    }

    @Test
    void messageWithoutAJobIdIsDeadLettered() {
        publishRaw("{}");
        awaitDeadLetter();
        assertQueueEmpty();
    }

    // ---- lost workers ----------------------------------------------------------------------

    /**
     * The broker closes the connection while a job is running, as it would for a crashed or partitioned
     * worker. The redelivered message takes the job over. The first worker is actually still alive and
     * later reports a failure; that late outcome must be thrown away.
     */
    @Test
    void lostWorkerIsReplacedAndItsLateOutcomeIsDiscarded() throws Exception {
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch firstDone = new CountDownLatch(1);
        extractor.script(text, () -> {
            firstStarted.countDown();
            releaseFirst.await();
            firstDone.countDown();
            throw new PermanentExtractionException("late failure from the lost worker");
        }, TestInvoices::valid);
        submit();
        firstStarted.await();

        RABBIT.execInContainer("rabbitmqctl", "close_all_connections", "simulated crash");

        Job job = awaitStatus(JobStatus.COMPLETED);
        assertThat(job.getAttempts()).isEqualTo(2);

        releaseFirst.countDown();
        firstDone.await();
        Thread.sleep(500); // give the late write a chance to do damage
        Job after = jobs.findById(id).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(JobStatus.COMPLETED);
        assertThat(after.getLastError()).isNull();
        assertThat(after.getUpdatedAt()).isEqualTo(job.getUpdatedAt());
    }

    @Test
    void jobThatKeepsKillingWorkersIsGivenUp() {
        insert(JobStatus.PROCESSING);
        jdbc.update("UPDATE jobs SET attempts = ? WHERE id = ?", MAX_ATTEMPTS, id);

        assertThatThrownBy(() -> service.process(new JobMessage(id), true))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class);

        Job job = jobs.findById(id).orElseThrow();
        assertThat(job.getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(job.getLastError()).contains("worker was lost");
        assertThat(extractor.callCount(text)).isZero();
    }

    @Test
    void onlyARedeliveredMessageMayTakeOverARunningJob() {
        extractor.script(text, TestInvoices::valid);
        insert(JobStatus.PROCESSING);

        service.process(new JobMessage(id), false);
        assertThat(jobs.findById(id).orElseThrow().getStatus()).isEqualTo(JobStatus.PROCESSING);
        assertThat(extractor.callCount(text)).as("ordinary duplicate").isZero();

        service.process(new JobMessage(id), true);
        assertThat(jobs.findById(id).orElseThrow().getStatus()).isEqualTo(JobStatus.COMPLETED);

        service.process(new JobMessage(id), true);
        assertThat(extractor.callCount(text)).as("redelivery of a finished job").isEqualTo(1);
    }

    // ---- helpers ---------------------------------------------------------------------------

    private void submit() {
        insert(JobStatus.PENDING);
        publish(id);
    }

    private void insert(JobStatus status) {
        jobs.save(new Job(id, "INVOICE_EXTRACTION", text, status, Instant.now()));
    }

    private void publish(UUID jobId) {
        rabbit.convertAndSend(RabbitConfig.JOBS_EXCHANGE, RabbitConfig.EXTRACT_ROUTING_KEY, new JobMessage(jobId));
    }

    private void publishRaw(String body) {
        Message m = MessageBuilder.withBody(body.getBytes()).setContentType("application/json").build();
        rabbit.send(RabbitConfig.JOBS_EXCHANGE, RabbitConfig.EXTRACT_ROUTING_KEY, m);
    }

    private Job awaitStatus(JobStatus status) {
        await().atMost(Duration.ofSeconds(30)).until(() -> jobs.findById(id).orElseThrow().getStatus() == status);
        return jobs.findById(id).orElseThrow();
    }

    private void awaitDeadLetter() {
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(deadLetterCount()).isEqualTo(1));
    }

    private void assertQueueEmpty() {
        assertThat(admin.getQueueInfo(RabbitConfig.JOB_QUEUE).getMessageCount()).isZero();
    }

    private int deadLetterCount() {
        return admin.getQueueInfo(RabbitConfig.DEAD_LETTER_QUEUE).getMessageCount();
    }

    private static long millisBetween(List<Long> nanos, int i) {
        return (nanos.get(i + 1) - nanos.get(i)) / 1_000_000;
    }
}
