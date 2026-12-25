package com.abdimaalik.clinic.messaging;

import java.time.LocalDateTime;
import java.util.UUID;

/** What the email worker needs to know about a booking. patientEmail may be null. */
public record AppointmentBookedEvent(
        UUID appointmentId,
        String patientName,
        String patientEmail,
        String clinicianName,
        LocalDateTime startTime,
        LocalDateTime endTime) {

    public static final String TYPE = "appointment.booked";
}
