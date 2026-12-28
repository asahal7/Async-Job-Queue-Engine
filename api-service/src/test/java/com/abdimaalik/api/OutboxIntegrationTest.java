package com.abdimaalik.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import com.abdimaalik.api.config.RabbitConfig;
import com.abdimaalik.api.domain.JobType;
import com.abdimaalik.api.dto.SubmitJobRequest;
import com.abdimaalik.api.service.JobService;
import com.fasterxml.jackson.databind.ObjectMapper;

/** A saved job is always published, whatever state the broker is in when it is submitted. */
@SpringBootTest
class OutboxIntegrationTest extends ContainersBase {

    private static final String QUEUE = "outbox-test-queue";

    @Autowired JobService jobService;
    @Autowired AmqpAdmin admin;
    @Autowired RabbitTemplate rabbit;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;

    @BeforeEach
    void bindQueue() {
        jdbc.update("DELETE FROM outbox");
        admin.declareQueue(new Queue(QUEUE));
        admin.declareBinding(new Binding(QUEUE, Binding.DestinationType.QUEUE,
                RabbitConfig.JOBS_EXCHANGE, RabbitConfig.EXTRACT_ROUTING_KEY, null));
        admin.purgeQueue(QUEUE);
    }

    @AfterEach
    void unbindQueue() {
        admin.deleteQueue(QUEUE);
    }

    @Test
    void submittedJobIsPublishedAndMarked() throws Exception {
        UUID id = submit();
        assertThat(receiveJobIds(1)).containsExactly(id);
        await().untilAsserted(() -> assertThat(unpublished()).isZero());
    }

    @Test
    void jobsSubmittedWhileTheBrokerIsDownArePublishedWhenItReturns() throws Exception {
        Set<UUID> submitted = new HashSet<>();
        RABBIT.execInContainer("rabbitmqctl", "stop_app");
        try {
            for (int i = 0; i < 20; i++) {
                submitted.add(submit());
            }
            await().atMost(Duration.ofSeconds(30)).until(() -> jdbc.queryForObject(
                    "SELECT COUNT(*) FROM outbox WHERE last_error IS NOT NULL", Integer.class) > 0);
            assertThat(unpublished()).isEqualTo(20);
        } finally {
            RABBIT.execInContainer("rabbitmqctl", "start_app");
            RABBIT.execInContainer("rabbitmqctl", "await_startup");
        }

        await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> assertThat(unpublished()).isZero());
        assertThat(receiveJobIds(20)).isEqualTo(submitted);
    }

    @Test
    void unroutableMessageIsKeptUntilAQueueExists() throws Exception {
        admin.deleteQueue(QUEUE);
        UUID id = submit();
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(jdbc.queryForObject(
                "SELECT last_error FROM outbox WHERE job_id = ?", String.class, id)).contains("NO_ROUTE"));
        assertThat(unpublished()).isEqualTo(1);

        bindQueueOnly();
        assertThat(receiveJobIds(1)).containsExactly(id);
        await().untilAsserted(() -> assertThat(unpublished()).isZero());
    }

    @Test
    void jobIsNotSavedIfTheOutboxRowCannotBeWritten() {
        long jobsBefore = jobCount();
        jdbc.execute("ALTER TABLE outbox RENAME TO outbox_hidden");
        try {
            assertThatThrownBy(this::submit);
        } finally {
            jdbc.execute("ALTER TABLE outbox_hidden RENAME TO outbox");
        }
        assertThat(jobCount()).isEqualTo(jobsBefore);
    }

    private void bindQueueOnly() {
        admin.declareQueue(new Queue(QUEUE));
        admin.declareBinding(new Binding(QUEUE, Binding.DestinationType.QUEUE,
                RabbitConfig.JOBS_EXCHANGE, RabbitConfig.EXTRACT_ROUTING_KEY, null));
    }

    private UUID submit() {
        return jobService.submitJob(new SubmitJobRequest(JobType.INVOICE_EXTRACTION, "text"), null).job().getId();
    }

    /** Reads until {@code expected} distinct ids arrive. Duplicates are allowed: delivery is at-least-once. */
    private Set<UUID> receiveJobIds(int expected) throws Exception {
        Set<UUID> ids = new HashSet<>();
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (ids.size() < expected && System.nanoTime() < deadline) {
            Message m = rabbit.receive(QUEUE, 500);
            if (m != null) {
                ids.add(UUID.fromString(json.readTree(m.getBody()).get("jobId").asText()));
            }
        }
        return ids;
    }

    private int unpublished() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM outbox WHERE published_at IS NULL", Integer.class);
    }

    private long jobCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM jobs", Long.class);
    }
}
