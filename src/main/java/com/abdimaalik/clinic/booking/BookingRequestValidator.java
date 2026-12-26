package com.abdimaalik.clinic.booking;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

/** Checks every field the LLM returned. A field that fails becomes a question, never a guess. */
@Component
public class BookingRequestValidator {

    static final int MAX_DAYS_AHEAD = 180;

    // STRICT rejects dates such as 2026-02-30 instead of moving them to the nearest real day.
    private static final DateTimeFormatter DATE =
            DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("HH:mm").withResolverStyle(ResolverStyle.STRICT);

    private static final String DAY =
            "(?:mon(?:day)?|tue(?:s|sday)?|wed(?:s|nesday)?|thu(?:rs?|rsday)?|fri(?:day)?|sat(?:urday)?|sun(?:day)?"
            + "|today|(?<!after )tomorrow)";
    /** "Thursday or Friday", "Thurs/Fri", "Monday morning or on Tuesday", "between Monday and Thursday". */
    private static final Pattern CHOICE_OF_DAYS = Pattern.compile(
            "\\b" + DAY + "\\b(?:\\s+\\S+){0,3}?\\s*(?:/|\\bor\\b|\\band\\b|\\bto\\b|-)\\s*(?:\\S+\\s+){0,3}?" + DAY + "\\b",
            Pattern.CASE_INSENSITIVE);

    private final Clock clock;

    public BookingRequestValidator(Clock clock) {
        this.clock = clock;
    }

    /** Exactly one of the two is set: a usable search, or the questions to ask. */
    public record Result(SlotSearch search, List<String> questions) {
    }

    public Result validate(String text, ParsedRequest parsed) {
        List<String> questions = new ArrayList<>();
        Specialty specialty = specialty(parsed.specialty(), questions);
        LocalDate date = date(text, parsed.date(), questions);
        LocalTime from = parse(parsed.from(), value -> LocalTime.parse(value, TIME));
        LocalTime to = parse(parsed.to(), value -> LocalTime.parse(value, TIME));

        if (from == null || to == null || !from.isBefore(to)) {
            questions.add("What time would suit you, for example \"morning\" or \"2pm to 4pm\"?");
        } else if (date != null && !date.atTime(to).isAfter(LocalDateTime.now(clock))) {
            questions.add("That time has already passed. When would you like to come in?");
        }

        return questions.isEmpty()
                ? new Result(new SlotSearch(specialty, date, from, to), List.of())
                : new Result(null, questions);
    }

    private static Specialty specialty(String value, List<String> questions) {
        Specialty specialty = parse(value, Specialty::valueOf);
        if (specialty == null) {
            questions.add("Who would you like to see? We have: " + Specialty.allLabels() + ".");
        }
        return specialty;
    }

    private LocalDate date(String text, String value, List<String> questions) {
        // Checked here as well as in the prompt, because the LLM sometimes just picks the first day.
        if (CHOICE_OF_DAYS.matcher(text).find()) {
            questions.add("You mentioned more than one day. Which one would you like?");
            return null;
        }
        LocalDate date = parse(value, v -> LocalDate.parse(v, DATE));
        LocalDate today = LocalDate.now(clock);
        if (date == null || contradictsWeekday(text, date)) {
            questions.add("Which day would you like?");
            return null;
        }
        if (date.isBefore(today)) {
            questions.add("That date is in the past. Which day would you like?");
            return null;
        }
        if (date.isAfter(today.plusDays(MAX_DAYS_AHEAD))) {
            questions.add("We only book up to " + MAX_DAYS_AHEAD + " days ahead. Which day would you like?");
            return null;
        }
        return date;
    }

    /**
     * LLMs can get calendar arithmetic wrong. If the user named one weekday and the
     * date falls on another, the date cannot be trusted.
     */
    private static boolean contradictsWeekday(String text, LocalDate date) {
        List<DayOfWeek> named = Arrays.stream(DayOfWeek.values())
                .filter(day -> Pattern.compile(
                        "\\b" + day.getDisplayName(TextStyle.FULL, Locale.UK) + "\\b",
                        Pattern.CASE_INSENSITIVE).matcher(text).find())
                .toList();
        return named.size() == 1 && named.get(0) != date.getDayOfWeek();
    }

    private interface Reader<T> {
        T read(String value);
    }

    private static <T> T parse(String value, Reader<T> reader) {
        if (value == null) {
            return null;
        }
        try {
            return reader.read(value);
        } catch (DateTimeParseException | IllegalArgumentException ex) {
            return null;
        }
    }
}
