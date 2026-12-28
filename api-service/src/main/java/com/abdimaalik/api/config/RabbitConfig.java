package com.abdimaalik.api.config;

import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The API only knows the exchange it publishes to. The worker owns the queues and bindings. If no queue
 * is bound yet, the broker returns the message as unroutable and the outbox keeps it for later.
 */
@Configuration
public class RabbitConfig {

    public static final String JOBS_EXCHANGE = "jobs";
    public static final String EXTRACT_ROUTING_KEY = "extract";

    @Bean
    DirectExchange jobsExchange() {
        return new DirectExchange(JOBS_EXCHANGE);
    }

    @Bean
    Jackson2JsonMessageConverter messageConverter() {
        return new Jackson2JsonMessageConverter();
    }
}
