package com.abdimaalik.api.messaging;

import java.util.UUID;

/** Only the id travels through the broker; the worker reads the invoice text from PostgreSQL. */
public record JobMessage(UUID jobId) {
}
