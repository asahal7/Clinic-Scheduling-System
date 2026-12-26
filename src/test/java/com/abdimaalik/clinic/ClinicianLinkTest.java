package com.abdimaalik.clinic;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

import com.abdimaalik.clinic.dto.AppointmentDTO;
import com.abdimaalik.clinic.dto.AppointmentResponseDTO;
import com.abdimaalik.clinic.service.ClinicService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** However a clinician's name is typed, it is one person with one diary. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class ClinicianLinkTest {

    @Autowired private ClinicService clinicService;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PostgreSQLContainer<?> postgres;

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM appointments");
    }

    @ParameterizedTest
    @ValueSource(strings = {"dr brown", "DR BROWN", "Dr. Brown", "Dr.Brown", "  Dr   Brown "})
    void everySpellingIsTheSamePerson(String spelling) {
        book("Dr Brown", "10:00");

        assertThatThrownBy(() -> book(spelling, "10:15")).hasMessageContaining("overlaps");
        assertThat(book(spelling, "11:00").getClinicianName()).isEqualTo("Dr Brown");
        assertThat(clinicService.getAppointments(spelling, null, null, Pageable.ofSize(10)).getTotalElements())
                .isEqualTo(2);
    }

    @Test
    void rejectsSomebodyWhoDoesNotWorkHere() {
        assertThatThrownBy(() -> book("Dr Brwon", "10:00"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("We don't have a clinician called \"Dr Brwon\".");
    }

    @Test
    void databaseRefusesUnknownCliniciansAndDuplicateSpellings() {
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO appointments (id, patient_name, clinician_name, start_time, end_time)
                VALUES (gen_random_uuid(), 'Test Patient', 'dr brown', '2027-03-01 10:00', '2027-03-01 10:30')"""))
                .hasMessageContaining("appointments_clinician_fk");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO clinicians VALUES ('DR. BROWN', 'DENTISTRY', 50)"))
                .hasMessageContaining("clinicians_key_idx");
    }

    @Test
    void bookingSaysWhichDayItIsEvenWhenItComesFromTheCache() {
        UUID id = book("Dr Brown", "10:00").getId();

        assertThat(clinicService.getAppointmentById(id).getDay()).isEqualTo("Monday 1 March 2027");
        assertThat(clinicService.getAppointmentById(id).getDay()).isEqualTo("Monday 1 March 2027");
    }

    @Test
    void migrationCorrectsOldSpellingsAndStopsOnUnknownNames() {
        jdbc.execute("DROP DATABASE IF EXISTS old_clinic");
        jdbc.execute("CREATE DATABASE old_clinic");
        var oldClinic = new DriverManagerDataSource(
                postgres.getJdbcUrl().replace("/" + postgres.getDatabaseName(), "/old_clinic"),
                postgres.getUsername(), postgres.getPassword());
        JdbcTemplate old = new JdbcTemplate(oldClinic);
        String insert = """
                INSERT INTO appointments (id, patient_name, clinician_name, start_time, end_time)
                VALUES (gen_random_uuid(), 'Test Patient', ?, '2027-03-01 10:00', '2027-03-01 10:30')""";
        String names = "SELECT clinician_name FROM appointments";

        Flyway.configure().dataSource(oldClinic).target("7").load().migrate();
        old.update(insert, "dr. brown");
        old.update(insert, "Dr Nobody");
        Flyway toV8 = Flyway.configure().dataSource(oldClinic).target("8").load();

        assertThatThrownBy(toV8::migrate).hasMessageContaining("Dr Nobody");
        assertThat(old.queryForList(names, String.class)).as("a failed migration changes nothing")
                .containsExactlyInAnyOrder("dr. brown", "Dr Nobody");

        old.update("DELETE FROM appointments WHERE clinician_name = 'Dr Nobody'");
        toV8.migrate();
        assertThat(old.queryForList(names, String.class)).containsExactly("Dr Brown");
    }

    private AppointmentResponseDTO book(String clinician, String time) {
        LocalDateTime start = LocalDateTime.parse("2027-03-01T" + time);
        return clinicService.scheduleAppointment(new AppointmentDTO(
                "Sara Khan", clinician, start, start.plusMinutes(30), new BigDecimal("50.00")));
    }
}
