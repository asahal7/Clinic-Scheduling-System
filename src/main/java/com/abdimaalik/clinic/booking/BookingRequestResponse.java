package com.abdimaalik.clinic.booking;

import java.util.List;

/** @param understoodAs null when more information is needed */
public record BookingRequestResponse(
        Status status,
        String message,
        SlotSearch understoodAs,
        List<AvailableSlot> options) {

    public enum Status { OPTIONS, NEEDS_INFO, NO_SLOTS }
}
