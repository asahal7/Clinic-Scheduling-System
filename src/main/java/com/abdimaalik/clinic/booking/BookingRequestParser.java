package com.abdimaalik.clinic.booking;

import java.time.LocalDate;

/** Turns a sentence into fields. The only thing an LLM does here, so providers can be swapped. */
public interface BookingRequestParser {

    /** @throws ParserUnavailableException if no answer could be obtained */
    ParsedRequest parse(String text, LocalDate today);
}
