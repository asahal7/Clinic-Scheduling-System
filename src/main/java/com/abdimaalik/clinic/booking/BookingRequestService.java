package com.abdimaalik.clinic.booking;

import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

import org.springframework.stereotype.Service;

import com.abdimaalik.clinic.booking.BookingRequestResponse.Status;

/**
 * Sentence in, bookable options out. Nothing is booked here: the user picks an option and
 * sends it to POST /appointments. Deliberately not @Transactional, so no database
 * connection is held while waiting for the LLM.
 */
@Service
public class BookingRequestService {

    static final int MAX_TEXT_LENGTH = 500;
    private static final DateTimeFormatter READABLE_DATE =
            DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.UK);

    private final BookingRequestParser parser;
    private final BookingRequestValidator validator;
    private final SlotFinder slotFinder;
    private final Clock clock;

    public BookingRequestService(BookingRequestParser parser, BookingRequestValidator validator,
                                 SlotFinder slotFinder, Clock clock) {
        this.parser = parser;
        this.validator = validator;
        this.slotFinder = slotFinder;
        this.clock = clock;
    }

    public BookingRequestResponse findOptions(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("Text must not be blank.");
        }
        if (text.length() > MAX_TEXT_LENGTH) {
            throw new IllegalArgumentException("Text must be at most " + MAX_TEXT_LENGTH + " characters.");
        }

        ParsedRequest parsed = parser.parse(text, LocalDate.now(clock));
        BookingRequestValidator.Result result = validator.validate(text, parsed);
        if (result.search() == null) {
            return new BookingRequestResponse(
                    Status.NEEDS_INFO, String.join(" ", result.questions()), null, List.of());
        }

        SlotSearch search = result.search();
        List<AvailableSlot> slots = slotFinder.findFreeSlots(search);
        // Spelling out the date lets the user catch a misreading before booking.
        String when = "%s on %s between %s and %s".formatted(
                search.specialty().label(), READABLE_DATE.format(search.date()), search.from(), search.to());
        return slots.isEmpty()
                ? new BookingRequestResponse(Status.NO_SLOTS,
                        "No free slots for a " + when + ". Please try another time.", search, slots)
                : new BookingRequestResponse(Status.OPTIONS,
                        "Free slots for a " + when + ". Choose one to book.", search, slots);
    }
}
