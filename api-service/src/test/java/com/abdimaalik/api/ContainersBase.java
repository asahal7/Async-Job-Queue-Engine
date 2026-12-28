package com.abdimaalik.api;

import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Shared PostgreSQL + RabbitMQ containers for API integration tests. They are started once per JVM
 * (singleton pattern) and reused by every test class, which keeps memory and run time low.
 */
@Testcontainers(disabledWithoutDocker = true)
// Tests call the sweeper directly; a scheduled run in the background would make them flaky.
@TestPropertySource(properties = "jobs.sweep-interval-ms=86400000")
public abstract class ContainersBase {

    @ServiceConnection
    protected static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @ServiceConnection
    protected static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:3-management");

    static {
        POSTGRES.start();
        RABBIT.start();
    }
}
