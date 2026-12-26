# Clinic Scheduling Engine

A backend appointment scheduling system built in Java and Spring Boot, designed around the concurrency and correctness problems that make booking systems hard in practice — double-booking prevention and consistent state under concurrent requests.

---

## Architecture

```
┌─────────────────┐        ┌──────────────────┐        ┌──────────────┐
│   REST Client   │───────▶│  Spring Boot API  │───────▶│  PostgreSQL  │
└─────────────────┘        └──────────────────┘        └──────────────┘
                                    │
                                    ▼
                             ┌──────────────┐
                             │    Redis     │
                             │   (Cache)    │
                             └──────────────┘
```

Confirmation emails are sent separately from the booking request:

```
booking + outbox row ──▶ relay ──▶ RabbitMQ ──▶ email worker ──▶ Mailpit
  (one transaction)     (every 1s)     │         (skips repeats)  (local test inbox)
                                       └─ 4 failed attempts ──▶ dead-letter queue
```

A booking request in plain English is read by an LLM, but only Java touches the database:

```
"a physio next Tuesday afternoon"
   │
   ▼
 Gemini ──▶ 4 text fields ──▶ Java checks each one ──▶ free slots from PostgreSQL ──▶ user picks one
   │                              │                                                      │
   └─ down or slow: 503,          └─ missing or unclear:                                 ▼
      book manually instead          ask the user                       POST /appointments (normal booking)
```

**Controller Layer** — handles HTTP requests, input validation, and structured error responses.

**Service Layer** — business logic, overlap prevention, and invariant enforcement.

**Repository Layer** — Spring Data JPA with pessimistic locking for concurrent booking safety.

---

## Key Engineering Decisions

**Database-enforced overlap rule** — a PostgreSQL exclusion constraint (`appointments_no_overlap`) rejects overlapping active appointments for a clinician, whichever code path writes them. Cancelled appointments are excluded, so they never block a slot.

**One clinician, one diary** — an appointment must belong to a clinician in the `clinicians` table (foreign key). Names are matched ignoring case, dots and extra spaces, so "dr. brown" and "Dr Brown" are the same person, and an unknown name is rejected instead of creating a second diary. Clinicians are linked by name, so two people cannot share the same name.

**Pessimistic locking** — each booking runs in a transaction that first takes a per-clinician PostgreSQL advisory lock (`pg_advisory_xact_lock`), so the overlap check and the insert cannot interleave. Two simultaneous requests for the same clinician slot cannot both succeed, while bookings for different clinicians proceed in parallel. The constraint alone also prevents double booking, but concurrent inserts can then deadlock (see [Results](#results)), so both are kept.

**Transactional outbox** — a booking and its "appointment booked" event are saved in one transaction, so a crash or a RabbitMQ outage cannot lose the event or announce a booking that was rolled back. A relay publishes unsent rows and marks them sent only after the broker confirms.

**Idempotent email worker** — delivery is at least once, so the worker records each message ID and skips repeats. Failures are retried with increasing waits, then moved to a dead-letter queue. A crash between sending an email and committing its ID could still repeat that one email; SMTP offers no way to rule that out.

**Test email only** — mail goes to a local Mailpit server, and the worker refuses any recipient outside `example.com`.

**The LLM only reads text** — Gemini turns a sentence into a specialty, date and time range, sent as strict JSON. It has no access to the database and cannot book. Java treats its answer as untrusted input: every field is validated, a date that contradicts the weekday the user named is rejected, and anything missing or open, such as "Thursday or Friday", becomes a question instead of a guess. The reply spells out the date so the user can catch a misreading before booking.

**Booking works without the LLM** — calls time out after 10 seconds, a quick overload error is retried once, and a rate limit pauses calls for as long as Gemini asks. When it is unavailable the API returns 503 and points to `GET /available-slots`, the same search without AI. The provider sits behind the `BookingRequestParser` interface, and tests use a fake.

**Redis cache-aside pattern** — `GET /appointments/{id}` is served from Redis where possible. Status changes update the cached entry. TTL is set to 10 minutes.

**Flyway migrations** — schema changes are versioned and applied automatically at startup; Hibernate only validates the schema (`ddl-auto=validate`), ensuring reproducible environments across local and CI.

**DTO boundary** — entities are never leaked through the API layer. All responses use DTOs with a clean separation between persistence and transport models.

**Appointment lifecycle** — appointments move through a defined set of states: `CONFIRMED` → `COMPLETED`, `CANCELLED`, or `NO_SHOW`. Status transitions are enforced in the service layer.

---

## Tech Stack

| Layer | Technology |
|---|---|
| Language | Java 21 |
| Framework | Spring Boot |
| Database | PostgreSQL |
| ORM | Spring Data JPA + Hibernate |
| Cache | Redis |
| Messaging | RabbitMQ |
| Email (local testing) | Mailpit |
| Migrations | Flyway |
| Language model | Gemini API (`gemini-3.5-flash-lite`) |
| Build | Maven |
| Testing | JUnit 5 · Spring Integration Tests |
| Containerisation | Docker + Docker Compose |

---

## API Endpoints

| Method | Endpoint | Description |
|---|---|---|
| POST | `/appointments` | Book a new appointment |
| POST | `/booking-requests` | Describe an appointment in plain English and get free slots |
| GET | `/available-slots` | Find free slots by specialty, date and time |
| GET | `/appointments` | List appointments (paginated, filterable) |
| GET | `/appointments/{id}` | Get appointment by ID |
| PATCH | `/appointments/{id}/cancel` | Cancel an appointment |
| PATCH | `/appointments/{id}/complete` | Mark an appointment as completed |
| PATCH | `/appointments/{id}/no-show` | Mark an appointment as no-show |

Filtering and sorting:

```
GET /appointments?clinicianName=Dr Smith
GET /appointments?patientName=Alice Johnson
GET /appointments?status=CONFIRMED
GET /appointments?page=0&size=10&sortBy=startTime&direction=asc
```

Example request:

```json
{
  "patientName": "Alice Johnson",
  "patientEmail": "alice@example.com",
  "clinicianName": "Dr Smith",
  "startTime": "2026-03-20T10:00:00",
  "endTime": "2026-03-20T10:30:00",
  "fee": 75.00
}
```

`patientEmail` is optional; without it, no confirmation email is sent.

Example response:

```json
{
  "id": "9b5d1c21-3b44-4d1a-9a20-cc2d97fa87a1",
  "patientName": "Alice Johnson",
  "clinicianName": "Dr Smith",
  "startTime": "2026-03-20T10:00:00",
  "endTime": "2026-03-20T10:30:00",
  "fee": 75.00,
  "status": "CONFIRMED",
  "day": "Friday 20 March 2026"
}
```

Example of booking in plain English:

```
POST /booking-requests
{"text": "Can I see a physio next Tuesday afternoon?"}
```

```json
{
  "status": "OPTIONS",
  "message": "Free slots for a physiotherapist on Tuesday 29 December 2026 between 12:00 and 17:00. Choose one to book.",
  "understoodAs": {"specialty": "PHYSIOTHERAPY", "date": "2026-12-29", "from": "12:00:00", "to": "17:00:00"},
  "options": [
    {"clinicianName": "Priya Shah", "startTime": "2026-12-29T12:00:00", "endTime": "2026-12-29T12:30:00", "fee": 60.00, "day": "Tuesday 29 December 2026"}
  ]
}
```

`status` is `OPTIONS`, `NO_SLOTS` or `NEEDS_INFO`, where `message` holds the question to answer. To confirm, send the chosen option with a `patientName` to `POST /appointments`. A slot is not held until then, so if somebody else takes it first the booking is rejected as an overlap.

Error responses are structured and centralised via `GlobalExceptionHandler`:

```json
{
  "timestamp": "2026-03-19T10:12:34",
  "message": "Appointment overlaps with an existing appointment"
}
```

---

## Results

Measured by [`ConcurrentBookingStressTest`](src/test/java/com/abdimaalik/clinic/ConcurrentBookingStressTest.java) (JUnit 5 + Testcontainers, real PostgreSQL 16): **2,000 booking requests from 200 concurrent HTTP clients** against 10 clinicians, all targeting the same 4-hour window with overlapping 30/60-minute slots, so ~97% of requests collide. After the run, the database is checked with SQL for any pair of overlapping active appointments.

| | Without per-clinician lock | With lock (current) |
|---|---|---|
| Double bookings (overlapping pairs in DB) | **5–16 per run** (3/3 runs) | **0** (4/4 runs) |
| Accepted / rejected as overlap | 60–65 / 1,935–1,940 | 58–60 / 1,940–1,942 |
| Server errors (non-200/400) | 0 | 0 |
| Throughput | 1,490–1,720 req/s | **1,280–1,360 req/s** |
| Latency p50 / p95 | 88–107 ms / 319–414 ms | 118–132 ms / 354–420 ms |

Serialising bookings per clinician costs ~15–20% throughput under this worst-case contention and eliminates double booking entirely. Every accepted booking is persisted and every rejection returns the standard overlap error.

Environment: Apple M2 (8 cores, 8 GB RAM), Docker Desktop with a 4 GB VM, test JVM capped at `-Xmx512m`. Latency includes all 200 clients queueing at once. Reproduce with:

```
mvn test -Dtest=ConcurrentBookingStressTest
```

### Is the lock still needed with the exclusion constraint?

The same test with the constraint in place, with and without the lock:

| | Constraint only (3 runs) | Constraint + lock (current, 1 run) |
|---|---|---|
| Double bookings | 0 / 0 / 0 | 0 |
| Server errors (500) | 0 / 29 / 44 | 0 |
| Deadlocks reported by PostgreSQL | 0 / 87 / 132 | 0 |
| Throughput (req/s) | 907 / 75 / 55 | 889 |

The constraint guarantees correctness; the lock keeps simultaneous bookings from deadlocking against each other.

### Patient search index

`GET /appointments?patientName=...` searches with `LIKE '%text%'`, which a B-tree index cannot serve. Migration V5 adds a trigram (GIN) index. Measured on 550,000 fake appointments, PostgreSQL 18, median of 9 runs with data in memory:

| | Before | After |
|---|---|---|
| Plan | Parallel Seq Scan | Bitmap Index Scan |
| Execution time | 41.5 ms | 5.5 ms |
| Pages read | 7,311 | 218 |

The index takes 16 MB and adds some work to each insert. Reproduce with `scripts/index-benchmark/run.sh`, which uses its own temporary database.

### Reading booking requests

Test phrases with fixed expected answers, including typos, UK phrases such as "Thursday week", missing details, symptoms without a specialty, attempts to override the instructions, and dates around year end and a leap day. Each has 4 fields, and a detail the user did not give must come back as null.

| Model | Fields correct | Phrases fully correct |
|---|---|---|
| `gemini-3.5-flash-lite`, first version (50 phrases, same in 2 runs) | 199/200 | 49/50 |
| `gemini-3.5-flash-lite`, current prompt (56 phrases, 1 run) | 224/224 | 56/56 |

The first version read "dentist Thursday or Friday morning" as Thursday instead of leaving it open. The prompt now covers this, Java also checks for it, and six phrases about choosing between days were added. The prompt was changed after seeing that mistake, and the phrases and the prompt had the same author, so a perfect score here does not mean real users will always be read correctly.

`gemini-3.8-flash` was the first choice but is not measured: it was overloaded that day, and the free tier allowed only 20 requests a day for it. The evaluation saves its answers and continues where it stopped:

```
mvn test -Dtest=GeminiEvaluationTest -Dgemini.eval=true
```

Add `-Dgemini.eval.model=...` to test another model.

---

## Project Structure

```
src/main/java/com/abdimaalik/clinic/
├── booking/
├── config/
├── controller/
├── domain/
├── dto/
├── exception/
├── messaging/
├── repository/
├── service/
└── ClinicSchedulingApplication.java

src/main/resources/db/migration/
├── V1__create_appointments_table.sql
├── V2__add_fee_to_appointments.sql
├── V3__add_appointment_status.sql
├── V4__prevent_overlapping_appointments.sql
├── V5__index_patient_name_search.sql
├── V6__add_outbox_and_processed_messages.sql
├── V7__add_clinicians.sql
└── V8__link_appointments_to_clinicians.sql
```

---

## Running Locally

### Option 1: Docker Compose (API and PostgreSQL only)

Prerequisites: Docker and Docker Compose installed.

```
git clone https://github.com/asahal7/clinic-scheduling-system.git
cd clinic-scheduling-system
docker compose up --build
```

Server starts at http://localhost:8081. PostgreSQL and the application container are configured automatically. Redis, RabbitMQ and Mailpit are not included yet, so caching and confirmation emails need Option 2.

### Option 2: Maven + local services

Prerequisites: PostgreSQL and Redis running locally. For confirmation emails, also RabbitMQ and Mailpit (`brew install rabbitmq mailpit`); bookings work without them and the emails are sent once they are running. Sent emails appear at http://localhost:8025.

```
git clone https://github.com/asahal7/clinic-scheduling-system.git
cd clinic-scheduling-system

psql -U postgres -c "CREATE DATABASE clinic_db;"
```

To use `POST /booking-requests`, get a [Gemini API key](https://aistudio.google.com/apikey) and set it as an environment variable. Everything else works without it. Never put the key in a file in this repository. The text of a request is sent to Google, so use fake data only.

```
export GEMINI_API_KEY=your-key
```

Configure `src/main/resources/application.properties`:

```
spring.datasource.url=jdbc:postgresql://localhost:5432/clinic_db
spring.datasource.username=postgres
spring.datasource.password=yourpassword
spring.jpa.hibernate.ddl-auto=validate
spring.flyway.enabled=true
```

Run the application:

```
mvn spring-boot:run
```

Server starts at http://localhost:8080. Flyway applies all migrations automatically on startup.

Run tests:

```
mvn test
```

---

## Connect

- LinkedIn: [abdimaalik-sahal](https://linkedin.com/in/abdimaalik-sahal-33bbab336/)
- GitHub: [asahal7](https://github.com/asahal7)
