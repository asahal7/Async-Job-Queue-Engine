package com.abdimaalik.api.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.abdimaalik.api.domain.Job;
import com.abdimaalik.api.dto.SubmitJobRequest;
import com.abdimaalik.api.exception.IdempotencyKeyReusedException;
import com.abdimaalik.api.exception.JobNotFoundException;
import com.abdimaalik.api.exception.JobNotRetryableException;
import com.abdimaalik.api.outbox.OutboxRepository;
import com.abdimaalik.api.repository.JobRepository;

@Service
public class JobService {

    /** {@code replayed} is true when the request matched an earlier one by Idempotency-Key. */
    public record SubmitResult(Job job, boolean replayed) {
    }

    private final JobRepository jobRepository;
    private final OutboxRepository outbox;
    private final TransactionTemplate tx;

    public JobService(JobRepository jobRepository, OutboxRepository outbox,
                      PlatformTransactionManager transactionManager) {
        this.jobRepository = jobRepository;
        this.outbox = outbox;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /**
     * Creates a job, or returns the existing one if this Idempotency-Key was already used.
     *
     * The unique constraint on idempotency_key is what actually prevents duplicates: two concurrent
     * requests with the same key can both miss the first lookup, but only one INSERT can succeed.
     * The loser gets a constraint violation and returns the winner's job.
     */
    public SubmitResult submitJob(SubmitJobRequest request, String idempotencyKey) {
        String hash = idempotencyKey == null ? null : requestHash(request);

        if (idempotencyKey != null) {
            Optional<Job> existing = jobRepository.findByIdempotencyKey(idempotencyKey);
            if (existing.isPresent()) {
                return replay(existing.get(), hash);
            }
        }

        Job job;
        try {
            // Job and outbox row commit together: a saved job always has a message waiting to be sent.
            job = tx.execute(status -> {
                Job saved = jobRepository.saveAndFlush(
                        Job.newPending(request.type(), request.text(), idempotencyKey, hash));
                outbox.add(saved.getId());
                return saved;
            });
        } catch (DataIntegrityViolationException e) {
            if (idempotencyKey == null) {
                throw e;
            }
            Job winner = jobRepository.findByIdempotencyKey(idempotencyKey).orElseThrow(() -> e);
            return replay(winner, hash);
        }

        return new SubmitResult(job, false);
    }

    public Job getJob(UUID jobId) {
        return jobRepository.findById(jobId).orElseThrow(() -> new JobNotFoundException(jobId));
    }

    /** Puts a FAILED job back in the queue. Of several concurrent calls, only one succeeds. */
    public Job retryJob(UUID jobId) {
        tx.executeWithoutResult(status -> {
            if (jobRepository.resetFailed(jobId) == 0) {
                throw new JobNotRetryableException(jobId, getJob(jobId).getStatus());
            }
            outbox.add(jobId);
        });
        return getJob(jobId);
    }

    private static SubmitResult replay(Job existing, String requestHash) {
        if (!requestHash.equals(existing.getRequestHash())) {
            throw new IdempotencyKeyReusedException();
        }
        return new SubmitResult(existing, true);
    }

    private static String requestHash(SubmitJobRequest request) {
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            byte[] digest = sha256.digest(
                    (request.type().name() + "\n" + request.text()).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
