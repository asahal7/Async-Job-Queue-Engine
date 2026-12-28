package com.abdimaalik.worker.dto;

import java.util.UUID;

/** Only the id travels through the broker; the invoice text is read from PostgreSQL. */
public record JobMessage(UUID jobId) {
}
