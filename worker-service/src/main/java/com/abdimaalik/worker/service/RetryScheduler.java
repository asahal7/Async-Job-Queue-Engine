package com.abdimaalik.worker.service;

import java.time.Duration;

import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

import com.abdimaalik.worker.config.RabbitConfig;
import com.abdimaalik.worker.dto.JobMessage;

/** Parks a job message in a delay queue. When its TTL runs out, RabbitMQ moves it back to the work queue. */
@Component
public class RetryScheduler {

    private static final long CONFIRM_TIMEOUT_MS = 5_000;

    private final RabbitTemplate rabbitTemplate;

    public RetryScheduler(RabbitTemplate rabbitTemplate) {
        this.rabbitTemplate = rabbitTemplate;
    }

    /** Returns only once the broker has confirmed the message, otherwise throws. */
    public void schedule(JobMessage message, Duration delay) {
        rabbitTemplate.invoke(ops -> {
            ops.convertAndSend("", RabbitConfig.retryQueueName(delay), message);
            ops.waitForConfirmsOrDie(CONFIRM_TIMEOUT_MS);
            return null;
        });
    }
}
