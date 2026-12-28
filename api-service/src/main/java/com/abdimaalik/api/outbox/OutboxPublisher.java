package com.abdimaalik.api.outbox;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.abdimaalik.api.config.RabbitConfig;
import com.abdimaalik.api.messaging.JobMessage;
import com.abdimaalik.api.outbox.OutboxRepository.OutboxRow;

/**
 * Sends outbox rows to RabbitMQ and marks a row published only after the broker confirmed it.
 *
 * If the process dies after the confirm but before the commit, the row is sent again. That gives
 * at-least-once publishing; the worker's atomic claim makes the duplicate harmless.
 */
@Component
public class OutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);
    private static final int BATCH_SIZE = 100;
    private static final Duration CONFIRM_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration PAUSE_AFTER_FAILURE = Duration.ofSeconds(1);

    private final OutboxRepository outbox;
    private final RabbitTemplate rabbitTemplate;
    private final TransactionTemplate tx;
    private long pausedUntilNanos = System.nanoTime();

    public OutboxPublisher(OutboxRepository outbox, RabbitTemplate rabbitTemplate,
                           PlatformTransactionManager transactionManager) {
        this.outbox = outbox;
        this.rabbitTemplate = rabbitTemplate;
        this.tx = new TransactionTemplate(transactionManager);
    }

    @Scheduled(fixedDelayString = "${outbox.poll-interval-ms:200}")
    void publishPending() {
        if (System.nanoTime() - pausedUntilNanos < 0) {
            return;
        }
        boolean moreWaiting = true;
        while (moreWaiting) {
            moreWaiting = Boolean.TRUE.equals(tx.execute(status -> publishBatch()));
        }
    }

    @Scheduled(fixedDelayString = "PT1H")
    void deleteOldRows() {
        outbox.deletePublishedOlderThanDays(7);
    }

    /** @return true if a full batch went out cleanly, so there may be more rows waiting */
    private boolean publishBatch() {
        List<OutboxRow> rows = outbox.lockUnpublished(BATCH_SIZE);
        if (rows.isEmpty()) {
            return false;
        }

        // Send the whole batch first, then collect the confirms: one round trip instead of one per row.
        Map<Long, CorrelationData> inFlight = new LinkedHashMap<>();
        List<Long> failed = new ArrayList<>();
        String error = null;
        for (OutboxRow row : rows) {
            CorrelationData correlation = new CorrelationData(String.valueOf(row.id()));
            try {
                rabbitTemplate.convertAndSend(RabbitConfig.JOBS_EXCHANGE, RabbitConfig.EXTRACT_ROUTING_KEY,
                        new JobMessage(row.jobId()), correlation);
                inFlight.put(row.id(), correlation);
            } catch (AmqpException e) {
                failed.add(row.id());
                error = "Broker unavailable: " + e.getClass().getSimpleName();
                break; // The rest of the batch would fail the same way.
            }
        }

        List<Long> published = new ArrayList<>();
        long deadline = System.nanoTime() + CONFIRM_TIMEOUT.toNanos();
        for (Map.Entry<Long, CorrelationData> entry : inFlight.entrySet()) {
            String problem = awaitConfirm(entry.getValue(), deadline);
            if (problem == null) {
                published.add(entry.getKey());
            } else {
                failed.add(entry.getKey());
                error = problem;
            }
        }

        outbox.markPublished(published);
        if (!failed.isEmpty()) {
            outbox.markFailed(failed, error);
            pausedUntilNanos = System.nanoTime() + PAUSE_AFTER_FAILURE.toNanos();
            log.warn("Published {} of {} outbox rows, will retry the rest: {}", published.size(), rows.size(), error);
            return false;
        }
        return rows.size() == BATCH_SIZE;
    }

    /** @return null if the broker took responsibility for the message, otherwise what went wrong */
    private static String awaitConfirm(CorrelationData correlation, long deadlineNanos) {
        try {
            long remaining = Math.max(0, deadlineNanos - System.nanoTime());
            CorrelationData.Confirm confirm = correlation.getFuture().get(remaining, TimeUnit.NANOSECONDS);
            if (!confirm.isAck()) {
                return "Broker rejected the message: " + confirm.getReason();
            }
            // An unroutable message is returned AND acked, so an ack alone does not prove delivery to a queue.
            if (correlation.getReturned() != null) {
                return "Unroutable: " + correlation.getReturned().getReplyText();
            }
            return null;
        } catch (TimeoutException e) {
            return "No broker confirm in time";
        } catch (ExecutionException e) {
            return "Confirm failed: " + e.getCause();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "Interrupted while waiting for confirm";
        }
    }
}
