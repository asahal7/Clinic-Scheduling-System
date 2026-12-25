package com.abdimaalik.clinic.messaging;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Everything is durable, so queued messages survive a broker restart. */
@Configuration
public class RabbitConfig {

    public static final String EXCHANGE = "clinic.events";
    public static final String EMAIL_QUEUE = "clinic.booking-emails";
    public static final String EMAIL_DLQ = "clinic.booking-emails.dlq";

    @Bean
    DirectExchange eventsExchange() {
        return new DirectExchange(EXCHANGE);
    }

    /** A message rejected after its last retry moves to the dead-letter queue. */
    @Bean
    Queue emailQueue() {
        return QueueBuilder.durable(EMAIL_QUEUE)
                .deadLetterExchange("")
                .deadLetterRoutingKey(EMAIL_DLQ)
                .build();
    }

    @Bean
    Queue emailDeadLetterQueue() {
        return QueueBuilder.durable(EMAIL_DLQ).build();
    }

    @Bean
    Binding emailBinding(Queue emailQueue, DirectExchange eventsExchange) {
        return BindingBuilder.bind(emailQueue).to(eventsExchange).with(AppointmentBookedEvent.TYPE);
    }
}
