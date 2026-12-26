package com.abdimaalik.clinic.dto;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Writes a date with its weekday, so nobody has to work out which day 2026-12-29 is. */
public final class ReadableDay {

    private static final DateTimeFormatter FORMAT = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.UK);

    private ReadableDay() {
    }

    public static String of(LocalDate date) {
        return FORMAT.format(date);
    }
}
