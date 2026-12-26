package com.abdimaalik.clinic.booking;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Sends the test phrases to the real Gemini API and reports how many fields are right.
 * A measurement, not a pass/fail test, so it only runs when asked for:
 *
 * mvn test -Dtest=GeminiEvaluationTest -Dgemini.eval=true
 *
 * Answers are saved in target/, one file per model. If the free quota runs out, run it again
 * later and it continues with the phrases that have no answer yet.
 */
@EnabledIfSystemProperty(named = "gemini.eval", matches = "true")
class GeminiEvaluationTest {

    private static final Path PHRASES = Path.of("src/test/resources/booking/eval-phrases.txt");
    private static final String MODEL = System.getProperty("gemini.eval.model", "gemini-3.5-flash-lite");
    private static final Path ANSWERS = Path.of("target/eval-" + MODEL + ".tsv");
    private static final List<String> FIELDS = List.of("specialty", "date", "from", "to");
    private static final Duration TIME_LIMIT = Duration.ofMinutes(Long.getLong("gemini.eval.minutes", 8));
    private static final int MAX_FAILURES_IN_A_ROW = 5;
    private static final Duration GAP = Duration.ofSeconds(4);

    private record Phrase(LocalDate today, String text, List<String> expected) {
        String id() {
            return today + "|" + text;
        }
    }

    @Test
    void reportAccuracy() throws Exception {
        List<Phrase> phrases = readPhrases();
        Map<String, List<String>> answers = readAnswers();
        BookingRequestParser parser = new GeminiBookingRequestParser(
                new ObjectMapper(), Clock.systemUTC(), Objects.requireNonNullElse(System.getenv("GEMINI_API_KEY"), ""),
                "https://generativelanguage.googleapis.com", MODEL, Duration.ofSeconds(10), Duration.ofSeconds(1));

        Instant deadline = Instant.now().plus(TIME_LIMIT);
        int unavailable = 0;
        int failuresInARow = 0;
        for (Phrase phrase : phrases) {
            while (!answers.containsKey(phrase.id()) && failuresInARow < MAX_FAILURES_IN_A_ROW
                    && Instant.now().isBefore(deadline)) {
                try {
                    ParsedRequest parsed = parser.parse(phrase.text(), phrase.today());
                    List<String> actual = Arrays.asList(parsed.specialty(), parsed.date(), parsed.from(), parsed.to());
                    answers.put(phrase.id(), actual);
                    save(phrase.id(), actual);
                    failuresInARow = 0;
                } catch (ParserUnavailableException ex) {
                    unavailable++;
                    failuresInARow++;
                    System.out.println("EVAL no answer: " + ex.getMessage());
                }
                Thread.sleep(GAP);
            }
        }
        report(phrases, answers, unavailable);
    }

    private static void report(List<Phrase> phrases, Map<String, List<String>> answers, int unavailable) {
        int[] correct = new int[FIELDS.size()];
        int answered = 0;
        int allCorrect = 0;
        int guessed = 0;
        int missed = 0;
        for (Phrase phrase : phrases) {
            List<String> actual = answers.get(phrase.id());
            if (actual == null) {
                continue;
            }
            answered++;
            for (int i = 0; i < FIELDS.size(); i++) {
                if (Objects.equals(actual.get(i), phrase.expected().get(i))) {
                    correct[i]++;
                } else if (phrase.expected().get(i) == null) {
                    guessed++;
                } else if (actual.get(i) == null) {
                    missed++;
                }
            }
            if (actual.equals(phrase.expected())) {
                allCorrect++;
            } else {
                System.out.printf("EVAL wrong: \"%s\" (today %s)%n  expected %s%n  got      %s%n",
                        phrase.text(), phrase.today(), phrase.expected(), actual);
            }
        }

        int total = Arrays.stream(correct).sum();
        System.out.printf("EVAL model %s: %d of %d phrases answered, %d calls got no answer%n",
                MODEL, answered, phrases.size(), unavailable);
        for (int i = 0; i < FIELDS.size(); i++) {
            System.out.printf("EVAL %-9s %d/%d%n", FIELDS.get(i), correct[i], answered);
        }
        System.out.printf("EVAL fields correct: %d/%d; phrases fully correct: %d/%d%n",
                total, answered * FIELDS.size(), allCorrect, answered);
        System.out.printf("EVAL wrong fields: %d filled in when they should be null, %d null when stated, %d other%n",
                guessed, missed, answered * FIELDS.size() - total - guessed - missed);
    }

    private static List<Phrase> readPhrases() throws IOException {
        return Files.readAllLines(PHRASES).stream()
                .filter(line -> !line.startsWith("#") && !line.isBlank())
                .map(line -> line.split("\\|", -1))
                .map(cells -> new Phrase(LocalDate.parse(cells[0]), cells[1],
                        Arrays.stream(cells, 2, 6).map(cell -> cell.isEmpty() ? null : cell).toList()))
                .toList();
    }

    private static Map<String, List<String>> readAnswers() throws IOException {
        Map<String, List<String>> answers = new LinkedHashMap<>();
        if (Files.exists(ANSWERS)) {
            for (String line : Files.readAllLines(ANSWERS)) {
                String[] cells = line.split("\t", -1);
                answers.put(cells[0], Arrays.stream(cells, 1, 5).map(c -> c.equals("null") ? null : c).toList());
            }
        }
        return answers;
    }

    private static void save(String id, List<String> actual) throws IOException {
        Files.writeString(ANSWERS, id + "\t" + String.join("\t", actual.stream().map(String::valueOf).toList()) + "\n",
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }
}
