package com.abdimaalik.clinic.booking;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Runs the real client against a small local server that plays Gemini, including its bad days. */
class GeminiBookingRequestParserTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 26);
    private static final String GOOD_ANSWER = answer(
            "{\\\"specialty\\\":\\\"PHYSIOTHERAPY\\\",\\\"date\\\":\\\"2026-12-29\\\",\\\"from\\\":\\\"12:00\\\",\\\"to\\\":null}");

    private record Reply(int status, String body, long delayMs) {
        Reply(int status, String body) {
            this(status, body, 0);
        }
    }

    private final ObjectMapper json = new ObjectMapper();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final AtomicReference<String> keyHeader = new AtomicReference<>();
    private final AtomicReference<String> requestUri = new AtomicReference<>();
    private final MovableClock clock = new MovableClock();
    private volatile List<Reply> replies = List.of();
    private HttpServer server;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", exchange -> {
            requests.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            keyHeader.set(exchange.getRequestHeaders().getFirst("x-goog-api-key"));
            requestUri.set(exchange.getRequestURI().toString());
            Reply reply = replies.get(Math.min(requests.size(), replies.size()) - 1);
            try {
                Thread.sleep(reply.delayMs());
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            byte[] body = reply.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(reply.status(), body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void readsTheFourFieldsAndSendsTheKeyOnlyInAHeader() throws Exception {
        replies = List.of(new Reply(200, GOOD_ANSWER));

        ParsedRequest parsed = parser("test-key").parse("a physio on Tuesday", TODAY);

        assertThat(parsed).isEqualTo(new ParsedRequest("PHYSIOTHERAPY", "2026-12-29", "12:00", null));
        assertThat(keyHeader.get()).isEqualTo("test-key");
        assertThat(requestUri.get()).isEqualTo("/v1beta/models/test-model:generateContent");

        JsonNode sent = json.readTree(requests.get(0));
        assertThat(sent.at("/contents/0/parts/0/text").asText()).isEqualTo("a physio on Tuesday");
        assertThat(sent.at("/systemInstruction/parts/0/text").asText())
                .contains("Today is Saturday 2026-12-26", "Next week: Monday 2026-12-28, Tuesday 2026-12-29");
        assertThat(sent.at("/generationConfig/responseJsonSchema/required")).hasSize(4);
    }

    @Test
    void triesOnceMoreWhenGeminiIsOverloaded() {
        replies = List.of(new Reply(503, "{}"), new Reply(200, GOOD_ANSWER));

        assertThat(parser("k").parse("physio", TODAY).specialty()).isEqualTo("PHYSIOTHERAPY");
        assertThat(requests).hasSize(2);
    }

    @Test
    void givesUpAfterOneRetry() {
        replies = List.of(new Reply(503, "{}"));

        assertUnavailable(parser("k"), "failed");
        assertThat(requests).hasSize(2);
    }

    @Test
    void doesNotRetryAfterASlowFailure() {
        replies = List.of(new Reply(503, "{}", 2_200), new Reply(200, GOOD_ANSWER));

        assertUnavailable(parser("k", Duration.ofSeconds(5)), "failed");
        assertThat(requests).hasSize(1);
    }

    @Test
    void stopsCallingGeminiUntilTheRateLimitDelayIsOver() {
        replies = List.of(
                new Reply(429, "{\"error\":{\"details\":[{\"retryDelay\": \"20s\"}]}}"),
                new Reply(200, GOOD_ANSWER));
        GeminiBookingRequestParser parser = parser("k");

        assertUnavailable(parser, "rate limit");
        clock.now = clock.now.plusSeconds(19);
        assertUnavailable(parser, "rate limit");
        assertThat(requests).hasSize(1);

        clock.now = clock.now.plusSeconds(3);
        assertThat(parser.parse("physio", TODAY).specialty()).isEqualTo("PHYSIOTHERAPY");
    }

    @Test
    void givesUpWhenGeminiIsTooSlow() {
        replies = List.of(new Reply(200, GOOD_ANSWER, 1_500));

        assertUnavailable(parser("k"), "failed");
        assertThat(requests).hasSize(1);
    }

    @Test
    void rejectsAnswersItCannotRead() {
        for (String body : List.of(
                answer("not json"),
                "{\"candidates\":[]}",
                "{}",
                GOOD_ANSWER.replace("STOP", "MAX_TOKENS"))) {
            replies = List.of(new Reply(200, body));
            assertUnavailable(parser("k"), "Gemini");
        }
    }

    @Test
    void doesNotCallGeminiWithoutAKey() {
        assertUnavailable(parser(""), "GEMINI_API_KEY is not set");
        assertThat(requests).isEmpty();
    }

    private static void assertUnavailable(BookingRequestParser parser, String message) {
        assertThatThrownBy(() -> parser.parse("physio", TODAY))
                .isInstanceOf(ParserUnavailableException.class)
                .hasMessageContaining(message);
    }

    private GeminiBookingRequestParser parser(String key) {
        return parser(key, Duration.ofMillis(500));
    }

    private GeminiBookingRequestParser parser(String key, Duration timeout) {
        return new GeminiBookingRequestParser(json, clock, key,
                "http://localhost:" + server.getAddress().getPort(), "test-model",
                timeout, Duration.ofMillis(10));
    }

    private static String answer(String escapedJson) {
        return """
                {"candidates":[{"finishReason":"STOP","content":{"parts":[
                  {"thought":true,"text":"thinking..."},{"text":"%s"}]}}]}""".formatted(escapedJson);
    }

    private static class MovableClock extends Clock {
        private volatile Instant now = Instant.parse("2026-12-26T10:00:00Z");

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            throw new UnsupportedOperationException();
        }
    }
}
