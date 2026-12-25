package com.abdimaalik.clinic;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailSendException;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.RabbitMQContainer;

import com.abdimaalik.clinic.dto.AppointmentDTO;
import com.abdimaalik.clinic.messaging.ConfirmationMailer;
import com.abdimaalik.clinic.messaging.OutboxRelay;
import com.abdimaalik.clinic.messaging.RabbitConfig;
import com.abdimaalik.clinic.service.ClinicService;
import com.fasterxml.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Booking -> outbox -> RabbitMQ -> email, and what happens when each step fails.
 * The relay's timer is off, so each test decides exactly when it runs.
 */
@SpringBootTest(properties = "spring.rabbitmq.listener.simple.auto-startup=true")
@Import({TestcontainersConfiguration.class, MessagingContainersConfiguration.class})
class OutboxMessagingTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(20);

    @Autowired private ClinicService clinicService;
    @Autowired private OutboxRelay relay;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private RabbitTemplate rabbitTemplate;
    @Autowired private RabbitAdmin rabbitAdmin;
    @Autowired private Binding emailBinding;
    @Autowired private RabbitMQContainer rabbit;
    @Autowired @Qualifier("mailpit") private GenericContainer<?> mailpit;

    @SpyBean private ConfirmationMailer mailer;

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM appointments");
        jdbc.update("DELETE FROM outbox_messages");
        jdbc.update("DELETE FROM processed_messages");
        rabbitAdmin.purgeQueue(RabbitConfig.EMAIL_QUEUE);
        rabbitAdmin.purgeQueue(RabbitConfig.EMAIL_DLQ);
        mailApi().delete().uri("/api/v1/messages").retrieve().toBodilessEntity();
    }

    @Test
    void bookingAndOutboxRowAreSavedTogetherOrNotAtAll() {
        book("10:00", "sara@example.com");
        assertThat(count("appointments")).isEqualTo(1);
        assertThat(count("outbox_messages")).isEqualTo(1);

        // A rejected booking must not announce anything.
        assertThatThrownBy(() -> book("10:15", "ali@example.com")).hasMessageContaining("overlaps");
        assertThat(count("outbox_messages")).isEqualTo(1);

        // If the outbox row cannot be written, the booking is rolled back too.
        jdbc.execute("ALTER TABLE outbox_messages ADD CONSTRAINT refuse_all CHECK (false) NOT VALID");
        try {
            assertThatThrownBy(() -> book("12:00", "ali@example.com")).hasMessageContaining("refuse_all");
        } finally {
            jdbc.execute("ALTER TABLE outbox_messages DROP CONSTRAINT refuse_all");
        }
        assertThat(count("appointments")).isEqualTo(1);
    }

    @Test
    void crashAfterCommitStillSendsTheEmailLater() {
        // The app "dies" here: the booking is committed but nothing was published.
        book("10:00", "sara@example.com");
        assertThat(unsent()).isEqualTo(1);
        assertThat(emails()).isZero();

        // After a restart, the relay finds the row.
        assertThat(relay.publishUnsent()).isEqualTo(1);

        awaitEmails(1);
        assertThat(unsent()).isZero();
        JsonNode mail = mailApi().get().uri("/api/v1/messages").retrieve().body(JsonNode.class)
                .get("messages").get(0);
        assertThat(mail.at("/To/0/Address").asText()).isEqualTo("sara@example.com");
        assertThat(mail.get("Snippet").asText()).contains("Dr Brown", "Monday 1 March 2027 at 10:00");
    }

    @Test
    void crashAfterBrokerConfirmButBeforeMarkingSentSendsOneEmail() {
        book("10:00", "sara@example.com");
        relay.publishUnsent();
        awaitEmails(1);

        // The crash lost the "sent" mark, so the relay publishes the same row again.
        jdbc.update("UPDATE outbox_messages SET sent_at = NULL");
        assertThat(relay.publishUnsent()).isEqualTo(1);

        assertNoExtraEmailAfter(1);
    }

    @Test
    void brokerDownKeepsTheBookingAndSendsTheEmailOnceItIsBack() throws Exception {
        rabbitmqctl("stop_app");
        try {
            book("10:00", "sara@example.com");
            assertThat(relay.publishUnsent()).isZero();
            assertThat(count("appointments")).isEqualTo(1);
            assertThat(unsent()).isEqualTo(1);
        } finally {
            rabbitmqctl("start_app");
        }

        await().atMost(TIMEOUT).ignoreExceptions().until(() -> relay.publishUnsent() == 1);
        awaitEmails(1);
        assertThat(unsent()).isZero();
    }

    @Test
    void sameMessageDeliveredTwiceSendsOneEmail() {
        UUID messageId = UUID.randomUUID();
        rabbitTemplate.send(RabbitConfig.EMAIL_QUEUE, message(messageId, "sara@example.com"));
        rabbitTemplate.send(RabbitConfig.EMAIL_QUEUE, message(messageId, "sara@example.com"));

        awaitEmails(1);
        assertNoExtraEmailAfter(1);
    }

    @Test
    void temporaryMailFailureIsRetriedUntilItWorks() {
        doThrow(new MailSendException("mail server down"))
                .doThrow(new MailSendException("mail server down"))
                .doCallRealMethod()
                .when(mailer).sendConfirmation(any());

        book("10:00", "sara@example.com");
        relay.publishUnsent();

        awaitEmails(1);
        verify(mailer, times(3)).sendConfirmation(any());
        assertThat(deadLetters()).isZero();
    }

    @Test
    void messageThatAlwaysFailsGoesToTheDeadLetterQueue() {
        // The mailer refuses any address outside example.com, so this can never succeed.
        book("10:00", "someone@real-domain.test");
        relay.publishUnsent();

        await().atMost(TIMEOUT).until(() -> deadLetters() == 1);
        verify(mailer, times(4)).sendConfirmation(any());
        assertThat(emails()).isZero();
        assertThat(count("processed_messages")).as("a failed message is not recorded as handled").isZero();
    }

    @Test
    void messageThatNoQueueReceivesIsNotMarkedSent() {
        rabbitAdmin.removeBinding(emailBinding);
        try {
            book("10:00", "sara@example.com");
            assertThat(relay.publishUnsent()).isZero();
            assertThat(unsent()).isEqualTo(1);
        } finally {
            rabbitAdmin.declareBinding(emailBinding);
        }
    }

    @Test
    void bookingWithoutAnEmailAddressSendsNothing() {
        book("10:00", null);
        relay.publishUnsent();

        assertNoExtraEmailAfter(0);
        assertThat(deadLetters()).isZero();
    }

    private void book(String start, String email) {
        LocalDateTime from = LocalDateTime.parse("2027-03-01T" + start);
        AppointmentDTO dto = new AppointmentDTO(
                "Sara Khan", "Dr Brown", from, from.plusMinutes(30), new BigDecimal("50.00"));
        dto.setPatientEmail(email);
        clinicService.scheduleAppointment(dto);
    }

    private static Message message(UUID id, String email) {
        String json = """
                {"appointmentId":"%s","patientName":"Sara Khan","patientEmail":"%s","clinicianName":"Dr Brown",
                 "startTime":"2027-03-01T10:00:00","endTime":"2027-03-01T10:30:00"}
                """.formatted(UUID.randomUUID(), email);
        return MessageBuilder.withBody(json.getBytes(StandardCharsets.UTF_8)).setMessageId(id.toString()).build();
    }

    /**
     * The queue has one consumer and keeps order, so once this marker's email arrives,
     * everything queued before it has been handled. No guessing with sleeps.
     */
    private void assertNoExtraEmailAfter(int expected) {
        rabbitTemplate.send(RabbitConfig.EMAIL_QUEUE, message(UUID.randomUUID(), "marker@example.com"));
        await().atMost(TIMEOUT).until(() -> mailApi().get()
                .uri("/api/v1/search?query={q}", "to:marker@example.com")
                .retrieve().body(JsonNode.class).get("messages").size() == 1);
        assertThat(emails()).isEqualTo(expected + 1);
    }

    private void awaitEmails(int expected) {
        await().atMost(TIMEOUT).until(() -> emails() == expected);
    }

    private int emails() {
        return mailApi().get().uri("/api/v1/messages").retrieve().body(JsonNode.class).get("total").asInt();
    }

    private RestClient mailApi() {
        return RestClient.create("http://" + mailpit.getHost() + ":"
                + mailpit.getMappedPort(MessagingContainersConfiguration.MAILPIT_API_PORT));
    }

    private int deadLetters() {
        return (int) rabbitAdmin.getQueueInfo(RabbitConfig.EMAIL_DLQ).getMessageCount();
    }

    private int unsent() {
        return jdbc.queryForObject("SELECT count(*) FROM outbox_messages WHERE sent_at IS NULL", Integer.class);
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }

    private void rabbitmqctl(String command) throws Exception {
        var result = rabbit.execInContainer("rabbitmqctl", command);
        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
    }
}
