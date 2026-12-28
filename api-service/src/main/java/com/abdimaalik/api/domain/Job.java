package com.abdimaalik.api.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;


import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "jobs")
public class Job {

    @Id
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 50)
    private JobType type;

    @Column(name = "input_text", nullable = false, columnDefinition = "TEXT")
    private String inputText;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private JobStatus status;

    @Column(name = "idempotency_key")
    private String idempotencyKey;

    @Column(name = "request_hash", length = 64)
    private String requestHash;

    @Column(nullable = false)
    private int attempts;

    @Column(columnDefinition = "TEXT")
    private String lastError;

    @JdbcTypeCode(SqlTypes.JSON)
    private InvoiceResult result;

    @JdbcTypeCode(SqlTypes.JSON)
    private List<String> reviewReasons;

    @Column(nullable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant updatedAt;

    protected Job() {
    }

    public static Job newPending(JobType type, String inputText, String idempotencyKey, String requestHash) {
        Job job = new Job();
        job.id = UUID.randomUUID();
        job.type = type;
        job.inputText = inputText;
        job.status = JobStatus.PENDING;
        job.idempotencyKey = idempotencyKey;
        job.requestHash = requestHash;
        job.createdAt = Instant.now();
        job.updatedAt = job.createdAt;
        return job;
    }

    public UUID getId() { return id; }
    public JobType getType() { return type; }
    public String getInputText() { return inputText; }
    public JobStatus getStatus() { return status; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public String getRequestHash() { return requestHash; }
    public int getAttempts() { return attempts; }
    public String getLastError() { return lastError; }
    public InvoiceResult getResult() { return result; }
    public List<String> getReviewReasons() { return reviewReasons; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
