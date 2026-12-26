package com.abdimaalik.clinic.booking;

/** The LLM is down, slow, rate limited, not configured, or sent something unreadable. */
public class ParserUnavailableException extends RuntimeException {

    public ParserUnavailableException(String message) {
        super(message);
    }

    public ParserUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
