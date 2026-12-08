package com.abdimaalik.worker.service;

import java.time.LocalDateTime;
import java.util.UUID;

import org.springframework.stereotype.Service;

import com.abdimaalik.worker.domain.Job;
import com.abdimaalik.worker.domain.JobStatus;
import com.abdimaalik.worker.dto.JobMessage;
import com.abdimaalik.worker.repository.JobRepository;

@Service
public class JobProcessingService {

    private final JobRepository jobRepository;

    public JobProcessingService(JobRepository jobRepository) {
        this.jobRepository = jobRepository;
    }

    /**
     * Processes a job idempotently.
     *
     * The job is first claimed with an atomic PENDING -> PROCESSING transition. A delivery that
     * cannot claim the job is a duplicate and is acknowledged without doing any work: the job is
     * already COMPLETED/FAILED, or another worker is processing it right now.
     *
     * Exception: if RabbitMQ marks the message as redelivered and the job is still PROCESSING, the
     * worker that held it lost its broker connection before acknowledging, so this delivery takes
     * the job over. Without this, a worker crash mid-job would leave the job stuck in PROCESSING.
     *
     * @param redelivered RabbitMQ's redelivered flag for this message
     */
    public void process(JobMessage message, boolean redelivered) {
        UUID jobId = message.getJobId();

        System.out.println("Looking up job: " + jobId);

        boolean claimed = jobRepository.claim(jobId, redelivered, LocalDateTime.now()) == 1;

        Job job = jobRepository.findById(jobId)
                .orElseThrow(() -> new RuntimeException("Job not found: " + jobId));

        if (!claimed) {
            System.out.println("Skipped duplicate delivery: " + jobId + " (status " + job.getStatus() + ")");
            return;
        }

        System.out.println("Marked PROCESSING: " + jobId);

        try {
            simulateWork(message);

            job.setStatus(JobStatus.COMPLETED);
            job.setErrorMessage(null);
            job.setUpdatedAt(LocalDateTime.now());
            jobRepository.save(job);
            System.out.println("Marked COMPLETED: " + jobId);

        } catch (Exception e) {
            job.setStatus(JobStatus.FAILED);
            job.setErrorMessage(e.getMessage());
            job.setUpdatedAt(LocalDateTime.now());
            jobRepository.save(job);
            System.out.println("Marked FAILED: " + jobId + " | reason: " + e.getMessage());
        }
    }

    protected void simulateWork(JobMessage message) throws InterruptedException {
        Thread.sleep(3000);

        if ("FAIL".equalsIgnoreCase(message.getPayload())) {
            throw new RuntimeException("Simulated job failure");
        }
    }
}
