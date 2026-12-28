package com.abdimaalik.api.dto;

import java.util.UUID;

import com.abdimaalik.api.domain.JobStatus;

public record SubmitJobResponse(UUID jobId, JobStatus status) {
}
