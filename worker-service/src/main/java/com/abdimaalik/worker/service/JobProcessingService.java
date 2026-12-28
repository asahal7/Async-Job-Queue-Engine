package com.abdimaalik.worker.service;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.stereotype.Service;

import com.abdimaalik.worker.dto.JobMessage;
import com.abdimaalik.worker.extraction.InvoiceExtractor;
import com.abdimaalik.worker.extraction.TransientExtractionException;
import com.abdimaalik.worker.repository.JobRepository;
import com.abdimaalik.worker.store.ClaimedJob;
import com.abdimaalik.worker.store.JobStore;
import com.abdimaalik.worker.validation.InvoiceValidator;
import com.abdimaalik.worker.validation.ValidationResult;

/**
 * Handles one delivery of a job message. How this method ends decides what RabbitMQ does with it:
 * returning acknowledges the message, AmqpRejectAndDontRequeueException sends it to the dead-letter
 * queue, and any other exception (database or broker trouble) puts it back on the queue.
 */
@Service
public class JobProcessingService {

    private static final Logger log = LoggerFactory.getLogger(JobProcessingService.class);

    private final JobStore store;
    private final JobRepository jobs;
    private final InvoiceExtractor extractor;
    private final InvoiceValidator validator;
    private final RetryPolicy retryPolicy;
    private final RetryScheduler retryScheduler;

    public JobProcessingService(JobStore store, JobRepository jobs, InvoiceExtractor extractor,
                                InvoiceValidator validator, RetryPolicy retryPolicy, RetryScheduler retryScheduler) {
        this.store = store;
        this.jobs = jobs;
        this.extractor = extractor;
        this.validator = validator;
        this.retryPolicy = retryPolicy;
        this.retryScheduler = retryScheduler;
    }

    /**
     * @param redelivered RabbitMQ's flag for "delivered before but never acknowledged". The worker that had
     *                    the message is gone, so a job still in PROCESSING may be taken over. An ordinary
     *                    duplicate does not have the flag and leaves a running job alone.
     */
    public void process(JobMessage message, boolean redelivered) {
        UUID jobId = message.jobId();
        if (jobId == null) {
            throw new AmqpRejectAndDontRequeueException("Message has no job id");
        }

        Optional<ClaimedJob> claim = store.claim(jobId, redelivered);
        if (claim.isEmpty()) {
            if (!jobs.existsById(jobId)) {
                throw new AmqpRejectAndDontRequeueException("No job with id " + jobId);
            }
            log.info("Skipped duplicate delivery of job {}", jobId);
            return;
        }

        ClaimedJob job = claim.get();
        if (job.attempt() > retryPolicy.maxAttempts()) {
            // Only reachable when workers keep dying mid-job, so no failure was ever recorded.
            failPermanently(job, "Gave up: the worker was lost on every one of "
                    + retryPolicy.maxAttempts() + " attempts");
            return;
        }

        String output;
        ValidationResult validation;
        try {
            output = extractor.extract(job.inputText());
            validation = validator.validate(output, job.inputText());
        } catch (InterruptedException e) {
            // Shutting down. Leave the job in PROCESSING; the redelivered message will take it over.
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while processing job " + jobId, e);
        } catch (TransientExtractionException e) {
            retryOrFail(message, job, e);
            return;
        } catch (RuntimeException e) {
            // PermanentExtractionException, or a bug. Neither gets better by trying again.
            failPermanently(job, describe(e));
            return;
        }

        // Bad output is a result, not an error: asking the same model again would likely give the same answer.
        if (store.saveResult(job, validation, output)) {
            log.info("Job {} finished on attempt {}, problems found: {}", jobId, job.attempt(), validation.problems().size());
        } else {
            logFenced(job);
        }
    }

    private void retryOrFail(JobMessage message, ClaimedJob job, TransientExtractionException e) {
        Optional<Duration> delay = retryPolicy.delayAfter(job.attempt(), e.retryAfter());
        if (delay.isEmpty()) {
            failPermanently(job, "Gave up after " + job.attempt() + " attempts. Last error: " + describe(e));
            return;
        }
        // Database first, then message. If we die in between, the unacknowledged original is redelivered
        // and finds the job PENDING. The other way round, a fast retry message could arrive while the job
        // is still PROCESSING, be skipped as a duplicate, and leave the job PENDING with no message.
        if (!store.releaseForRetry(job, describe(e))) {
            logFenced(job);
            return;
        }
        retryScheduler.schedule(message, delay.get());
        log.warn("Job {} attempt {} failed, retrying in {}: {}", job.id(), job.attempt(), delay.get(), describe(e));
    }

    /** Marks the job FAILED and rejects the message, which moves it to the dead-letter queue. */
    private void failPermanently(ClaimedJob job, String error) {
        if (!store.fail(job, error)) {
            logFenced(job);
            return;
        }
        log.error("Job {} failed on attempt {}: {}", job.id(), job.attempt(), error);
        throw new AmqpRejectAndDontRequeueException("Job " + job.id() + " failed: " + error);
    }

    private static void logFenced(ClaimedJob job) {
        log.warn("Job {} was taken over by another worker; discarding the outcome of claim {}", job.id(), job.token());
    }

    private static String describe(Exception e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }
}
