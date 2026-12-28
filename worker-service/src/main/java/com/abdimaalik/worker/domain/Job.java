package com.abdimaalik.worker.domain;

import java.time.Instant;
import java.util.UUID;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Read model of a job. All state changes go through JobStore, which uses conditional updates. */
@Entity
@Table(name = "jobs")
public class Job {

    @Id
    private UUID id;

    @Column(nullable = false, length = 50)
    private String type;

    @Column(name = "input_text", nullable = false, columnDefinition = "TEXT")
    private String inputText;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private JobStatus status;

    @Column(nullable = false)
    private int attempts;

    @Column(nullable = false)
    private long claimToken;

    @Column(columnDefinition = "TEXT")
    private String lastError;

    @JdbcTypeCode(SqlTypes.JSON)
    private String result;

    @JdbcTypeCode(SqlTypes.JSON)
    private String reviewReasons;

    @Column(columnDefinition = "TEXT")
    private String rawOutput;

    @Column(nullable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant updatedAt;

    protected Job() {
    }

    public Job(UUID id, String type, String inputText, JobStatus status, Instant createdAt) {
        this.id = id;
        this.type = type;
        this.inputText = inputText;
        this.status = status;
        this.createdAt = createdAt;
        this.updatedAt = createdAt;
    }

    public UUID getId() { return id; }
    public String getType() { return type; }
    public String getInputText() { return inputText; }
    public JobStatus getStatus() { return status; }
    public int getAttempts() { return attempts; }
    public long getClaimToken() { return claimToken; }
    public String getLastError() { return lastError; }
    public String getResult() { return result; }
    public String getReviewReasons() { return reviewReasons; }
    public String getRawOutput() { return rawOutput; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
