package com.abdimaalik.worker.config;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.abdimaalik.worker.service.RetryPolicy;

/**
 * <pre>
 * exchange "jobs" --extract--> jobs.extract --rejected / over the delivery limit--> jobs.dead
 *                      ^             |
 *                      |             | temporary failure
 *                      +--TTL over-- jobs.retry.&lt;delay&gt;
 * </pre>
 */
@Configuration
@EnableConfigurationProperties(RetryPolicy.class)
public class RabbitConfig {

    public static final String JOBS_EXCHANGE = "jobs";
    public static final String EXTRACT_ROUTING_KEY = "extract";
    public static final String JOB_QUEUE = "jobs.extract";
    public static final String DEAD_LETTER_QUEUE = "jobs.dead";

    /** Backstop enforced by the broker itself, in case the worker never gets to decide. */
    static final int DELIVERY_LIMIT = 20;

    /** One queue per delay: RabbitMQ only expires the message at the head, so mixed TTLs would block each other. */
    public static String retryQueueName(Duration delay) {
        return "jobs.retry." + delay.toMillis() + "ms";
    }

    @Bean
    DirectExchange jobsExchange() {
        return new DirectExchange(JOBS_EXCHANGE);
    }

    /** A quorum queue, because only those support a delivery limit. */
    @Bean
    Queue jobQueue() {
        return QueueBuilder.durable(JOB_QUEUE)
                .quorum()
                .deliveryLimit(DELIVERY_LIMIT)
                .deadLetterExchange("")
                .deadLetterRoutingKey(DEAD_LETTER_QUEUE)
                .build();
    }

    @Bean
    Binding jobQueueBinding(Queue jobQueue, DirectExchange jobsExchange) {
        return BindingBuilder.bind(jobQueue).to(jobsExchange).with(EXTRACT_ROUTING_KEY);
    }

    @Bean
    Declarables deadLetterAndRetryQueues(RetryPolicy retryPolicy) {
        List<Queue> queues = new ArrayList<>();
        queues.add(QueueBuilder.durable(DEAD_LETTER_QUEUE).build());
        for (Duration delay : retryPolicy.delays()) {
            queues.add(QueueBuilder.durable(retryQueueName(delay))
                    .ttl(Math.toIntExact(delay.toMillis()))
                    .deadLetterExchange(JOBS_EXCHANGE)
                    .deadLetterRoutingKey(EXTRACT_ROUTING_KEY)
                    .build());
        }
        return new Declarables(queues);
    }

    @Bean
    Jackson2JsonMessageConverter messageConverter() {
        return new Jackson2JsonMessageConverter();
    }
}
