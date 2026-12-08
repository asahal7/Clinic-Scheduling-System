package com.abdimaalik.clinic;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Stress test for the system's core invariant: a clinician can never hold two
 * overlapping active appointments, no matter how many clients book at once.
 *
 * 2,000 booking requests are fired over real HTTP by 200 concurrent clients at
 * 10 clinicians, all aimed at the same 4-hour window with heavily overlapping
 * 30/60-minute slots, so most requests collide. Afterwards the database itself
 * is checked with SQL for any overlapping pair.
 *
 * Runs against a real PostgreSQL (Testcontainers, postgres:16-alpine), sized
 * for an 8 GB machine. Redis is not needed: the booking path does not use the cache.
 */
@Testcontainers
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.jpa.show-sql=false")
class ConcurrentBookingStressTest {

    private static final int TOTAL_REQUESTS = 2_000;
    private static final int CONCURRENT_CLIENTS = 200;
    private static final int CLINICIANS = 10;
    private static final long SEED = 42L;
    private static final LocalDateTime WINDOW_START = LocalDateTime.of(2027, 1, 15, 9, 0);
    private static final String OVERLAP_MESSAGE =
            "Appointment overlaps with an existing active appointment for this clinician.";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withCommand("postgres", "-c", "shared_buffers=64MB", "-c", "max_connections=50");

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void noDoubleBookingUnderHeavyConcurrentLoad() throws Exception {
        jdbc.update("DELETE FROM appointments");

        List<HttpRequest> requests = buildRequests();
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        ExecutorService pool = Executors.newFixedThreadPool(CONCURRENT_CLIENTS);
        CountDownLatch go = new CountDownLatch(1);
        long[] latenciesNanos = new long[TOTAL_REQUESTS];
        List<Future<HttpResponse<String>>> futures = new ArrayList<>(TOTAL_REQUESTS);

        for (int i = 0; i < TOTAL_REQUESTS; i++) {
            final int idx = i;
            futures.add(pool.submit(() -> {
                go.await();
                long t0 = System.nanoTime();
                HttpResponse<String> r = client.send(requests.get(idx), HttpResponse.BodyHandlers.ofString());
                latenciesNanos[idx] = System.nanoTime() - t0;
                return r;
            }));
        }

        long start = System.nanoTime();
        go.countDown();
        List<HttpResponse<String>> responses = new ArrayList<>(TOTAL_REQUESTS);
        for (Future<HttpResponse<String>> f : futures) {
            responses.add(f.get(120, TimeUnit.SECONDS));
        }
        long elapsedNanos = System.nanoTime() - start;
        pool.shutdown();

        // ---- collect results -------------------------------------------------
        Map<Integer, Long> byStatus = new TreeMap<>(responses.stream()
                .collect(Collectors.groupingBy(HttpResponse::statusCode, Collectors.counting())));
        long successes = byStatus.getOrDefault(200, 0L);
        long rejections = byStatus.getOrDefault(400, 0L);
        long errors = TOTAL_REQUESTS - successes - rejections;

        Set<String> acceptedIds = new HashSet<>();
        long wrongRejectionMessages = 0;
        for (HttpResponse<String> r : responses) {
            JsonNode body = objectMapper.readTree(r.body());
            if (r.statusCode() == 200) {
                acceptedIds.add(body.get("id").asText());
            } else if (r.statusCode() == 400 && !OVERLAP_MESSAGE.equals(body.path("message").asText())) {
                wrongRejectionMessages++;
            }
        }

        Set<String> persistedIds = new HashSet<>(jdbc.queryForList(
                "SELECT id::text FROM appointments WHERE status <> 'CANCELLED'", String.class));

        Integer overlappingPairs = jdbc.queryForObject("""
                SELECT count(*) FROM appointments a
                JOIN appointments b
                  ON a.clinician_name = b.clinician_name
                 AND a.id < b.id
                 AND a.start_time < b.end_time
                 AND b.start_time < a.end_time
                WHERE a.status <> 'CANCELLED' AND b.status <> 'CANCELLED'
                """, Integer.class);

        long[] sorted = Arrays.stream(latenciesNanos).sorted().toArray();
        double seconds = elapsedNanos / 1e9;

        // ---- summary (printed before assertions so a failing run still reports) ----
        System.out.printf("""

                ================ Concurrent booking stress test ================
                 Booking requests        : %,d  (%d concurrent clients, %d clinicians)
                 Accepted (200)          : %,d
                 Rejected as overlap(400): %,d
                 Other responses / errors: %,d  %s
                 Persisted appointments  : %,d
                 Overlapping pairs in DB : %d   <-- double bookings
                 Wall time               : %.2f s
                 Throughput              : %,.0f requests/s
                 Latency p50 / p95 / p99 : %.1f / %.1f / %.1f ms
                ================================================================

                """,
                TOTAL_REQUESTS, CONCURRENT_CLIENTS, CLINICIANS,
                successes, rejections, errors, byStatus,
                persistedIds.size(), overlappingPairs,
                seconds, TOTAL_REQUESTS / seconds,
                percentileMs(sorted, 50), percentileMs(sorted, 95), percentileMs(sorted, 99));

        // ---- invariants -------------------------------------------------------
        assertThat(overlappingPairs).as("overlapping active appointments (double bookings)").isZero();
        assertThat(errors).as("responses other than 200/400").isZero();
        assertThat(wrongRejectionMessages).as("rejections with an unexpected message").isZero();
        assertThat(persistedIds).as("every accepted booking is persisted, and nothing else").isEqualTo(acceptedIds);
        assertThat(successes).as("the workload must actually create bookings").isPositive();
        assertThat(rejections).as("the workload must actually collide").isPositive();
    }

    /** Deterministic workload: every request targets the same 4-hour window, so most collide. */
    private List<HttpRequest> buildRequests() {
        Random random = new Random(SEED);
        URI uri = URI.create("http://localhost:" + port + "/appointments");
        List<HttpRequest> requests = new ArrayList<>(TOTAL_REQUESTS);
        for (int i = 0; i < TOTAL_REQUESTS; i++) {
            LocalDateTime start = WINDOW_START.plusMinutes(15L * random.nextInt(16));
            LocalDateTime end = start.plusMinutes(random.nextBoolean() ? 30 : 60);
            String body = """
                    {"patientName":"Patient %s","clinicianName":"Dr Stress %d",
                     "startTime":"%s","endTime":"%s","fee":60.00}
                    """.formatted(UUID.randomUUID(), i % CLINICIANS, start, end);
            requests.add(HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(60))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build());
        }
        return requests;
    }

    private static double percentileMs(long[] sortedNanos, int p) {
        int idx = (int) Math.ceil(p / 100.0 * sortedNanos.length) - 1;
        return sortedNanos[Math.max(0, idx)] / 1e6;
    }
}
