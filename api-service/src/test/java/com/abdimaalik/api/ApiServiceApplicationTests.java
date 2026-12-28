package com.abdimaalik.api;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Boots the full context against real PostgreSQL and RabbitMQ: Flyway must migrate the schema and
 * Hibernate (ddl-auto=validate) must accept the entities, or the context fails to start.
 */
@SpringBootTest
class ApiServiceApplicationTests extends ContainersBase {

    @Autowired JdbcTemplate jdbc;

    @Test
    void contextLoadsWithFlywayMigratedSchema() {
        Integer applied = jdbc.queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history WHERE success", Integer.class);
        assertThat(applied).isPositive();
    }
}
