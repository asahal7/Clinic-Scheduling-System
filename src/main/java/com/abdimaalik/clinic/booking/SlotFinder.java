package com.abdimaalik.clinic.booking;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Finds free 30-minute slots. Read only: a slot is not held until it is booked. */
@Repository
public class SlotFinder {

    static final LocalTime OPENS = LocalTime.of(9, 0);
    static final LocalTime CLOSES = LocalTime.of(17, 0);
    static final int SLOT_MINUTES = 30;
    private static final int MAX_OPTIONS = 5;

    // The overlap condition mirrors the appointments_no_overlap constraint, so it can use its index.
    private static final String FREE_SLOTS = """
            SELECT c.name, slot.start_time, slot.start_time + interval '30 minutes' AS end_time, c.consultation_fee
            FROM clinicians c
            CROSS JOIN generate_series(?::timestamp, ?::timestamp, interval '30 minutes') AS slot(start_time)
            WHERE c.specialty = ?
              AND NOT EXISTS (
                  SELECT 1 FROM appointments a
                  WHERE a.clinician_name = c.name
                    AND a.status <> 'CANCELLED'
                    AND tsrange(a.start_time, a.end_time, '[)')
                        && tsrange(slot.start_time, slot.start_time + interval '30 minutes', '[)'))
            ORDER BY slot.start_time, c.name
            LIMIT ?
            """;

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public SlotFinder(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public List<AvailableSlot> findFreeSlots(SlotSearch search) {
        DayOfWeek day = search.date().getDayOfWeek();
        if (day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY) {
            return List.of();
        }

        LocalDateTime earliest = search.date().atTime(search.from().isBefore(OPENS) ? OPENS : search.from());
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime firstStart = roundUpToSlot(earliest.isBefore(now) ? now : earliest);
        LocalDateTime lastStart = search.date()
                .atTime(search.to().isAfter(CLOSES) ? CLOSES : search.to())
                .minusMinutes(SLOT_MINUTES);

        // generate_series returns nothing when the first start is after the last.
        return jdbc.query(FREE_SLOTS,
                (rs, row) -> new AvailableSlot(
                        rs.getString("name"),
                        rs.getObject("start_time", LocalDateTime.class),
                        rs.getObject("end_time", LocalDateTime.class),
                        rs.getBigDecimal("consultation_fee")),
                firstStart, lastStart, search.specialty().name(), MAX_OPTIONS);
    }

    private static LocalDateTime roundUpToSlot(LocalDateTime time) {
        LocalDateTime slot = time.toLocalDate().atTime(time.getHour(), time.getMinute() / SLOT_MINUTES * SLOT_MINUTES);
        return slot.isBefore(time) ? slot.plusMinutes(SLOT_MINUTES) : slot;
    }
}
