package com.abdimaalik.clinic.messaging;

import java.time.format.DateTimeFormatter;
import java.util.Locale;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

@Component
public class ConfirmationMailer {

    private static final DateTimeFormatter WHEN =
            DateTimeFormatter.ofPattern("EEEE d MMMM yyyy 'at' HH:mm", Locale.UK);

    private final JavaMailSender mailSender;
    private final String allowedDomain;

    public ConfirmationMailer(JavaMailSender mailSender,
                              @Value("${clinic.mail.allowed-recipient-domain}") String allowedDomain) {
        this.mailSender = mailSender;
        this.allowedDomain = allowedDomain;
    }

    public void sendConfirmation(AppointmentBookedEvent event) {
        // Second safety net after the local mail server: example.com can never be a real inbox.
        if (!event.patientEmail().toLowerCase(Locale.ROOT).endsWith("@" + allowedDomain)) {
            throw new IllegalArgumentException("Refusing to email an address outside " + allowedDomain);
        }

        SimpleMailMessage mail = new SimpleMailMessage();
        mail.setFrom("bookings@clinic.example.com");
        mail.setTo(event.patientEmail());
        mail.setSubject("Your appointment is confirmed");
        mail.setText("""
                Hello %s,

                Your appointment with %s is confirmed for %s.
                """.formatted(event.patientName(), event.clinicianName(), WHEN.format(event.startTime())));
        mailSender.send(mail);
    }
}
