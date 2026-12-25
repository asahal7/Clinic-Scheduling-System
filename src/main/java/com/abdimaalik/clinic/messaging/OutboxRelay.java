package com.abdimaalik.clinic.messaging;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Publishes unsent outbox rows and marks each one sent only once RabbitMQ confirms it.
 *
 * Delivery is at least once: a crash after the confirm but before the commit leaves the
 * row unsent, so it is published again with the same message ID and the worker skips it.
 */
@Component
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private static final int BATCH_SIZE = 100;
    private static final Duration CONFIRM_TIMEOUT = Duration.ofSeconds(5);

    private final OutboxRepository outbox;
    private final RabbitTemplate rabbitTemplate;

    public OutboxRelay(OutboxRepository outbox, RabbitTemplate rabbitTemplate) {
        this.outbox = outbox;
        this.rabbitTemplate = rabbitTemplate;
    }

    /** @return how many messages the broker confirmed */
    @Transactional
    public int publishUnsent() {
        Map<UUID, CorrelationData> inFlight = new LinkedHashMap<>();
        try {
            for (OutboxMessage message : outbox.lockUnsent(BATCH_SIZE)) {
                CorrelationData correlation = new CorrelationData(message.id().toString());
                rabbitTemplate.send(RabbitConfig.EXCHANGE, message.eventType(), toAmqp(message), correlation);
                inFlight.put(message.id(), correlation);
            }
        } catch (AmqpException ex) {
            log.warn("RabbitMQ unavailable, unsent messages stay in the outbox: {}", ex.getMessage());
        }

        // One deadline for the whole batch, so an unresponsive broker cannot hold the rows for long.
        long deadline = System.nanoTime() + CONFIRM_TIMEOUT.toNanos();
        int confirmed = 0;
        for (Map.Entry<UUID, CorrelationData> entry : inFlight.entrySet()) {
            if (isConfirmed(entry.getValue(), deadline)) {
                outbox.markSent(entry.getKey());
                confirmed++;
            } else {
                log.warn("Outbox message {} was not confirmed and will be retried", entry.getKey());
            }
        }
        return confirmed;
    }

    private static boolean isConfirmed(CorrelationData correlation, long deadline) {
        try {
            long remaining = Math.max(0, deadline - System.nanoTime());
            boolean ack = correlation.getFuture().get(remaining, TimeUnit.NANOSECONDS).isAck();
            // RabbitMQ also acks a message that no queue wanted, but returns it first.
            return ack && correlation.getReturned() == null;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException | TimeoutException ex) {
            return false;
        }
    }

    private static Message toAmqp(OutboxMessage message) {
        return MessageBuilder.withBody(message.payload().getBytes(StandardCharsets.UTF_8))
                .setMessageId(message.id().toString())
                .setContentType(MessageProperties.CONTENT_TYPE_JSON)
                .build();
    }
}
