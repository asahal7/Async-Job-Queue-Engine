package com.abdimaalik.worker.listener;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Component;

import com.abdimaalik.worker.config.RabbitConfig;
import com.abdimaalik.worker.dto.JobMessage;
import com.abdimaalik.worker.service.JobProcessingService;

@Component
public class JobListener {

    private static final Logger log = LoggerFactory.getLogger(JobListener.class);
    private static final long INFRASTRUCTURE_ERROR_PAUSE_MS = 1_000;

    private final JobProcessingService jobProcessingService;

    public JobListener(JobProcessingService jobProcessingService) {
        this.jobProcessingService = jobProcessingService;
    }

    @RabbitListener(queues = RabbitConfig.JOB_QUEUE)
    public void handleMessage(@Payload JobMessage message,
                              @Header(name = AmqpHeaders.REDELIVERED, defaultValue = "false") boolean redelivered) {
        try {
            jobProcessingService.process(message, redelivered);
        } catch (AmqpRejectAndDontRequeueException e) {
            throw e;
        } catch (RuntimeException e) {
            // The database or broker is unavailable. The message goes back on the queue; pause first so an
            // outage does not turn into thousands of redeliveries per second.
            log.error("Infrastructure error on job {}, returning the message to the queue", message.jobId(), e);
            pause();
            throw e;
        }
    }

    private static void pause() {
        try {
            Thread.sleep(INFRASTRUCTURE_ERROR_PAUSE_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
