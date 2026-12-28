package com.abdimaalik.api.controller;

import java.net.URI;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.abdimaalik.api.domain.Job;
import com.abdimaalik.api.dto.JobResponse;
import com.abdimaalik.api.dto.SubmitJobRequest;
import com.abdimaalik.api.dto.SubmitJobResponse;
import com.abdimaalik.api.exception.InvalidIdempotencyKeyException;
import com.abdimaalik.api.service.JobService;
import com.abdimaalik.api.service.JobService.SubmitResult;

import jakarta.validation.Valid;

@RestController
@RequestMapping("/jobs")
public class JobController {

    static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    static final String REPLAYED = "Idempotent-Replayed";
    private static final int MAX_KEY_LENGTH = 255;

    private final JobService jobService;

    public JobController(JobService jobService) {
        this.jobService = jobService;
    }

    /** 202 for a new job; a retry with the same Idempotency-Key gets the same job and Idempotent-Replayed: true. */
    @PostMapping
    public ResponseEntity<SubmitJobResponse> submitJob(
            @Valid @RequestBody SubmitJobRequest request,
            @RequestHeader(name = IDEMPOTENCY_KEY, required = false) String idempotencyKey) {
        SubmitResult result = jobService.submitJob(request, validateKey(idempotencyKey));
        Job job = result.job();
        ResponseEntity.BodyBuilder response = ResponseEntity.accepted().location(URI.create("/jobs/" + job.getId()));
        if (result.replayed()) {
            response.header(REPLAYED, "true");
        }
        return response.body(new SubmitJobResponse(job.getId(), job.getStatus()));
    }

    @GetMapping("/{jobId}")
    public JobResponse getJob(@PathVariable UUID jobId) {
        return JobResponse.from(jobService.getJob(jobId));
    }

    /** Re-queues a FAILED job. 409 if the job is in any other state. */
    @PostMapping("/{jobId}/retry")
    public ResponseEntity<SubmitJobResponse> retryJob(@PathVariable UUID jobId) {
        Job job = jobService.retryJob(jobId);
        return ResponseEntity.accepted().body(new SubmitJobResponse(job.getId(), job.getStatus()));
    }

    private static String validateKey(String key) {
        if (key == null) {
            return null;
        }
        if (key.isBlank() || key.length() > MAX_KEY_LENGTH || !key.chars().allMatch(c -> c >= 0x20 && c < 0x7F)) {
            throw new InvalidIdempotencyKeyException(
                    "Idempotency-Key must be 1-" + MAX_KEY_LENGTH + " printable ASCII characters");
        }
        return key;
    }
}
