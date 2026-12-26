package com.abdimaalik.clinic.booking;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class BookingRequestController {

    public record TextRequest(String text) {
    }

    private final BookingRequestService bookingRequests;
    private final SlotFinder slotFinder;

    public BookingRequestController(BookingRequestService bookingRequests, SlotFinder slotFinder) {
        this.bookingRequests = bookingRequests;
        this.slotFinder = slotFinder;
    }

    @PostMapping("/booking-requests")
    public BookingRequestResponse requestBooking(@RequestBody TextRequest request) {
        return bookingRequests.findOptions(request.text());
    }

    /** The same search without the LLM, so users can still find a slot when it is unavailable. */
    @GetMapping("/available-slots")
    public List<AvailableSlot> availableSlots(
            @RequestParam Specialty specialty,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(defaultValue = "09:00") @DateTimeFormat(pattern = "HH:mm") LocalTime from,
            @RequestParam(defaultValue = "17:00") @DateTimeFormat(pattern = "HH:mm") LocalTime to) {
        return slotFinder.findFreeSlots(new SlotSearch(specialty, date, from, to));
    }
}
