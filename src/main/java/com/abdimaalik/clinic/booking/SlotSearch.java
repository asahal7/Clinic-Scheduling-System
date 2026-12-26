package com.abdimaalik.clinic.booking;

import java.time.LocalDate;
import java.time.LocalTime;

/** A checked search: every field is present and makes sense. */
public record SlotSearch(Specialty specialty, LocalDate date, LocalTime from, LocalTime to) {
}
