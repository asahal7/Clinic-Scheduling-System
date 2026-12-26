package com.abdimaalik.clinic.booking;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class BookingRequestValidatorTest {

    // 23:30 UTC on Tuesday 6 July 2027 is already Wednesday 7 July in London (summer time).
    private final BookingRequestValidator validator = new BookingRequestValidator(
            Clock.fixed(Instant.parse("2027-07-06T23:30:00Z"), ZoneId.of("Europe/London")));

    @Test
    void acceptsACompleteRequest() {
        var result = validator.validate("physio next tuesday afternoon",
                new ParsedRequest("PHYSIOTHERAPY", "2027-07-13", "12:00", "17:00"));

        assertThat(result.questions()).isEmpty();
        assertThat(result.search()).isEqualTo(new SlotSearch(
                Specialty.PHYSIOTHERAPY, LocalDate.of(2027, 7, 13), LocalTime.NOON, LocalTime.of(17, 0)));
    }

    @ParameterizedTest
    @CsvSource(nullValues = "null", textBlock = """
            null,          2027-07-13, 12:00, 17:00, Who would you like to see
            CARDIOLOGY,    2027-07-13, 12:00, 17:00, Who would you like to see
            physiotherapy, 2027-07-13, 12:00, 17:00, Who would you like to see
            PHYSIOTHERAPY, null,       12:00, 17:00, Which day
            PHYSIOTHERAPY, 2027-02-30, 12:00, 17:00, Which day
            PHYSIOTHERAPY, 13/07/2027, 12:00, 17:00, Which day
            PHYSIOTHERAPY, 2027-07-06, 12:00, 17:00, in the past
            PHYSIOTHERAPY, 2029-07-13, 12:00, 17:00, days ahead
            PHYSIOTHERAPY, 2027-07-13, null,  17:00, What time
            PHYSIOTHERAPY, 2027-07-13, 12:00, null,  What time
            PHYSIOTHERAPY, 2027-07-13, 25:00, 26:00, What time
            PHYSIOTHERAPY, 2027-07-13, 2pm,   5pm,   What time
            PHYSIOTHERAPY, 2027-07-13, 17:00, 12:00, What time
            PHYSIOTHERAPY, 2027-07-13, 12:00, 12:00, What time
            PHYSIOTHERAPY, 2027-07-07, 00:00, 00:15, already passed
            """)
    void asksAboutAnyFieldItCannotUse(String specialty, String date, String from, String to, String question) {
        var result = validator.validate("some request", new ParsedRequest(specialty, date, from, to));

        assertThat(result.search()).isNull();
        assertThat(result.questions()).singleElement().asString().contains(question);
    }

    @Test
    void asksAboutEverythingThatIsMissingAtOnce() {
        var result = validator.validate("I need an appointment", new ParsedRequest(null, null, null, null));

        assertThat(result.questions()).hasSize(3);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "dentist Thursday or Friday morning",
            "dentist Thurs/Fri morning",
            "dentist on Thursday morning or maybe on Friday",
            "dentist between Monday and Thursday",
            "dentist Mon-Wed",
            "dentist today or tomorrow",
            "dentist Sat or Sun"})
    void asksWhichDayWhenTheUserNamesMoreThanOneEvenIfTheLlmPickedOne(String text) {
        var result = validator.validate(text, new ParsedRequest("DENTISTRY", "2027-07-08", "09:00", "12:00"));

        assertThat(result.search()).isNull();
        assertThat(result.questions()).containsExactly("You mentioned more than one day. Which one would you like?");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "dentist on Thursday, morning or afternoon",
            "dentist Thursday 9am to 11am",
            "not Friday, Thursday please, dentist",
            "dentist the day after tomorrow",
            "I sat on the sun lounger and need a dentist on Thursday"})
    void doesNotAskWhenOnlyOneDayIsMeant(String text) {
        var result = validator.validate(text, new ParsedRequest("DENTISTRY", "2027-07-08", "09:00", "12:00"));

        assertThat(result.questions()).isEmpty();
    }

    @Test
    void doesNotTrustADateThatFallsOnADifferentWeekdayThanTheUserNamed() {
        var wednesday = new ParsedRequest("PHYSIOTHERAPY", "2027-07-14", "12:00", "17:00");

        assertThat(validator.validate("physio on TUESDAY afternoon", wednesday).questions())
                .singleElement().asString().contains("Which day");
        assertThat(validator.validate("not Tuesday, Wednesday please, physio, afternoon", wednesday).search())
                .isNotNull();
    }
}
