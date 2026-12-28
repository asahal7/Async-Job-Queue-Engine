package com.abdimaalik.api.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.abdimaalik.api.config.RabbitConfig;
import com.abdimaalik.api.domain.Job;
import com.abdimaalik.api.dto.SubmitJobRequest;
import com.abdimaalik.api.exception.IdempotencyKeyReusedException;
import com.abdimaalik.api.exception.JobNotFoundException;
import com.abdimaalik.api.messaging.JobMessage;
import com.abdimaalik.api.repository.JobRepository;

@Service
public class JobService {

    /** {@code replayed} is true when the request matched an earlier one by Idempotency-Key. */
    public record SubmitResult(Job job, boolean replayed) {
    }

    private final JobRepository jobRepository;
    private final RabbitTemplate rabbitTemplate;
    private final TransactionTemplate tx;

    public JobService(JobRepository jobRepository, RabbitTemplate rabbitTemplate,
                      PlatformTransactionManager transactionManager) {
        this.jobRepository = jobRepository;
        this.rabbitTemplate = rabbitTemplate;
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
            job = tx.execute(status -> jobRepository.saveAndFlush(
                    Job.newPending(request.type(), request.text(), idempotencyKey, hash)));
        } catch (DataIntegrityViolationException e) {
            if (idempotencyKey == null) {
                throw e;
            }
            Job winner = jobRepository.findByIdempotencyKey(idempotencyKey).orElseThrow(() -> e);
            return replay(winner, hash);
        }

        rabbitTemplate.convertAndSend(RabbitConfig.JOB_QUEUE,
                new JobMessage(job.getId(), job.getType().name(), job.getInputText()));
        return new SubmitResult(job, false);
    }

    public Job getJob(UUID jobId) {
        return jobRepository.findById(jobId).orElseThrow(() -> new JobNotFoundException(jobId));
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
