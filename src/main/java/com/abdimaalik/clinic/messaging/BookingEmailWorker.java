package com.abdimaalik.clinic.messaging;

import java.io.IOException;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Sends one confirmation email per message ID.
 *
 * The ID is recorded in the same transaction that sends the email: if sending fails, the
 * ID rolls back and the retry is not mistaken for a duplicate. Retries and the move to
 * the dead-letter queue are configured in application.properties and RabbitConfig.
 */
@Component
public class BookingEmailWorker {

    private static final Logger log = LoggerFactory.getLogger(BookingEmailWorker.class);

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final ConfirmationMailer mailer;

    public BookingEmailWorker(JdbcTemplate jdbc, ObjectMapper objectMapper, ConfirmationMailer mailer) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.mailer = mailer;
    }

    @RabbitListener(queues = RabbitConfig.EMAIL_QUEUE)
    @Transactional(rollbackFor = Exception.class)
    public void handle(Message message) throws IOException {
        UUID messageId = UUID.fromString(message.getMessageProperties().getMessageId());
        if (!markProcessed(messageId)) {
            log.info("Message {} was already handled, skipping", messageId);
            return;
        }

        AppointmentBookedEvent event = objectMapper.readValue(message.getBody(), AppointmentBookedEvent.class);
        if (event.patientEmail() != null) {
            mailer.sendConfirmation(event);
        }
    }

    /** If another worker is handling the same ID right now, this waits for it to commit or roll back. */
    private boolean markProcessed(UUID messageId) {
        return jdbc.update("INSERT INTO processed_messages (message_id) VALUES (?) ON CONFLICT DO NOTHING",
                messageId) == 1;
    }
}
