package com.abdimaalik.clinic.booking;

/**
 * Exactly what the LLM returned, before any checking. Fields are plain strings because the
 * model's output is untrusted: BookingRequestValidator decides whether they are usable.
 * Null means the user did not say, or was not clear.
 */
public record ParsedRequest(String specialty, String date, String from, String to) {
}
