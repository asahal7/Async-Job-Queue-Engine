package com.abdimaalik.worker;

import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Shared PostgreSQL + RabbitMQ containers, started once per JVM. The database is migrated with
 * api-service's own Flyway scripts, so the worker's entities are validated against the real schema.
 *
 * Each class closes its Spring context when done: a cached context would keep consuming from the
 * shared queue and steal messages from the next test class.
 */
@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext
@TestPropertySource(properties = {
        "extractor.provider=stub", // never call Gemini from integration tests
        "spring.flyway.enabled=true",
        "spring.flyway.locations=filesystem:../api-service/src/main/resources/db/migration"
})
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
