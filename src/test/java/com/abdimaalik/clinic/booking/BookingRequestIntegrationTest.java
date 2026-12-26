package com.abdimaalik.clinic.booking;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.abdimaalik.clinic.TestcontainersConfiguration;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The whole flow against real PostgreSQL, with a fake in place of the LLM. */
@SpringBootTest
@Import({TestcontainersConfiguration.class, BookingRequestIntegrationTest.Fakes.class})
@AutoConfigureMockMvc
class BookingRequestIntegrationTest {

    /** Returns whatever the test sets, or fails if the test sets nothing. */
    static class FakeParser implements BookingRequestParser {
        ParsedRequest answer;

        @Override
        public ParsedRequest parse(String text, LocalDate today) {
            if (answer == null) {
                throw new ParserUnavailableException("fake outage");
            }
            return answer;
        }
    }

    @TestConfiguration
    static class Fakes {
        @Bean
        @Primary
        FakeParser fakeParser() {
            return new FakeParser();
        }

        /** Saturday 26 December 2026, 10:00 in London. */
        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(Instant.parse("2026-12-26T10:00:00Z"), ZoneId.of("Europe/London"));
        }
    }

    @Autowired private FakeParser parser;
    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper json;

    @BeforeEach
    void reset() {
        jdbc.update("DELETE FROM appointments");
        parser.answer = new ParsedRequest("PHYSIOTHERAPY", "2026-12-29", "12:00", "17:00");
    }

    @Test
    void offersSlotsAndBooksNothingUntilTheUserConfirmsOne() throws Exception {
        String response = ask()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("OPTIONS"))
                .andExpect(jsonPath("$.message").value(containsString("Tuesday 29 December 2026")))
                .andExpect(jsonPath("$.options[0].day").value("Tuesday 29 December 2026"))
                .andExpect(jsonPath("$.options", hasSize(5)))
                .andReturn().getResponse().getContentAsString();
        assertThat(appointmentCount()).isZero();

        // Confirming is an ordinary booking: the option plus the patient's name.
        JsonNode option = json.readTree(response).at("/options/0");
        ObjectNode booking = option.deepCopy();
        booking.put("patientName", "Alice Example");
        mvc.perform(post("/appointments").contentType(MediaType.APPLICATION_JSON).content(booking.toString()))
                .andExpect(status().isOk());
        assertThat(appointmentCount()).isEqualTo(1);

        // It is no longer offered, and somebody else who saw it cannot take it.
        String second = ask().andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(second).at("/options")).doesNotContain(option);
        mvc.perform(post("/appointments").contentType(MediaType.APPLICATION_JSON).content(booking.toString()))
                .andExpect(status().isBadRequest());
    }

    @Test
    void asksInsteadOfGuessing() throws Exception {
        parser.answer = new ParsedRequest(null, "2026-12-29", null, null);

        ask().andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("NEEDS_INFO"))
                .andExpect(jsonPath("$.message").value(containsString("Who would you like to see")))
                .andExpect(jsonPath("$.message").value(containsString("What time")))
                .andExpect(jsonPath("$.options", hasSize(0)));
    }

    @Test
    void usersCanStillFindAndBookASlotWhenTheLlmIsDown() throws Exception {
        parser.answer = null;
        ask().andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value(containsString("GET /available-slots")));

        String slots = mvc.perform(get("/available-slots?specialty=PHYSIOTHERAPY&date=2026-12-29&from=14:00"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].startTime").value("2026-12-29T14:00:00"))
                .andReturn().getResponse().getContentAsString();
        ObjectNode booking = json.readTree(slots).get(0).deepCopy();
        booking.put("patientName", "Alice Example");
        mvc.perform(post("/appointments").contentType(MediaType.APPLICATION_JSON).content(booking.toString()))
                .andExpect(status().isOk());
    }

    @Test
    void partlyOverlappedSlotsAreHiddenAndCancelledOnesComeBack() throws Exception {
        parser.answer = new ParsedRequest("DENTISTRY", "2026-12-29", "10:00", "11:30");
        String booking = mvc.perform(post("/appointments").contentType(MediaType.APPLICATION_JSON).content("""
                        {"patientName": "Alice Example", "clinicianName": "Dr Patel", "fee": 90,
                         "startTime": "2026-12-29T10:15:00", "endTime": "2026-12-29T10:45:00"}"""))
                .andReturn().getResponse().getContentAsString();

        ask().andExpect(jsonPath("$.options", hasSize(1)))
                .andExpect(jsonPath("$.options[0].startTime").value("2026-12-29T11:00:00"));

        mvc.perform(patch("/appointments/" + json.readTree(booking).get("id").asText() + "/cancel"));
        ask().andExpect(jsonPath("$.options", hasSize(3)));
    }

    @Test
    void offersNothingOutsideOpeningHours() throws Exception {
        parser.answer = new ParsedRequest("DENTISTRY", "2026-12-28", "17:00", "20:00");
        ask().andExpect(jsonPath("$.status").value("NO_SLOTS"));

        parser.answer = new ParsedRequest("DENTISTRY", "2027-01-02", "09:00", "17:00"); // a Saturday
        ask().andExpect(jsonPath("$.status").value("NO_SLOTS"));

        parser.answer = new ParsedRequest("DENTISTRY", "2026-12-28", "07:00", "10:10");
        ask().andExpect(jsonPath("$.options", hasSize(2)))
                .andExpect(jsonPath("$.options[0].startTime").value("2026-12-28T09:00:00"));
    }

    @Test
    void rejectsEmptyAndOverlongText() throws Exception {
        for (String text : new String[] {" ", "x".repeat(501)}) {
            mvc.perform(post("/booking-requests").contentType(MediaType.APPLICATION_JSON)
                            .content(json.createObjectNode().put("text", text).toString()))
                    .andExpect(status().isBadRequest());
        }
    }

    private ResultActions ask() throws Exception {
        return mvc.perform(post("/booking-requests").contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\": \"a request the fake does not read\"}"));
    }

    private int appointmentCount() {
        return jdbc.queryForObject("SELECT count(*) FROM appointments", Integer.class);
    }
}
