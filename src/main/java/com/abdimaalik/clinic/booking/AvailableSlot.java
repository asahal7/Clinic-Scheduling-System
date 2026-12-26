package com.abdimaalik.clinic.booking;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** Uses the same field names as POST /appointments, so a chosen slot can be sent straight back. */
public record AvailableSlot(
        String clinicianName,
        LocalDateTime startTime,
        LocalDateTime endTime,
        BigDecimal fee) {
}
