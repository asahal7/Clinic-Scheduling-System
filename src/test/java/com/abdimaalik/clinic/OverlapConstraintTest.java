package com.abdimaalik.clinic;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import com.abdimaalik.clinic.dto.AppointmentDTO;
import com.abdimaalik.clinic.repository.AppointmentRepository;
import com.abdimaalik.clinic.service.ClinicService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;

/** Writes straight to PostgreSQL, bypassing the Java checks, to prove the database enforces the rule. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class OverlapConstraintTest {

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ClinicService clinicService;

    @SpyBean
    private AppointmentRepository appointmentRepository;

    @BeforeEach
    void cleanDatabase() {
        jdbc.update("DELETE FROM appointments");
    }

    @Test
    void rejectsOverlapForSameClinician() {
        insert("Dr Brown", "10:00", "10:30", "CONFIRMED");

        assertThatThrownBy(() -> insert("Dr Brown", "10:15", "10:45", "CONFIRMED"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("appointments_no_overlap");
        assertThat(count()).isEqualTo(1);
    }

    @Test
    void cancelledAppointmentDoesNotBlockTheSlot() {
        insert("Dr Brown", "10:00", "10:30", "CANCELLED");
        insert("Dr Brown", "10:00", "10:30", "CONFIRMED");
        insert("Dr Brown", "10:00", "10:30", "CANCELLED");

        assertThat(count()).isEqualTo(3);
    }

    @Test
    void cancelledAppointmentCannotBeRevivedIntoATakenSlot() {
        UUID cancelled = insert("Dr Brown", "10:00", "10:30", "CANCELLED");
        insert("Dr Brown", "10:00", "10:30", "CONFIRMED");

        assertThatThrownBy(() -> jdbc.update(
                "UPDATE appointments SET status = 'CONFIRMED' WHERE id = ?", cancelled))
                .hasMessageContaining("appointments_no_overlap");
    }

    @Test
    void allowsBackToBackAppointmentsAndOtherClinicians() {
        insert("Dr Brown", "10:00", "10:30", "CONFIRMED");
        insert("Dr Brown", "10:30", "11:00", "CONFIRMED");
        insert("Dr Smith", "10:00", "10:30", "CONFIRMED");

        assertThat(count()).isEqualTo(3);
    }

    @Test
    void rejectsZeroLengthAppointment() {
        assertThatThrownBy(() -> insert("Dr Brown", "10:00", "10:00", "CONFIRMED"))
                .hasMessageContaining("appointments_start_before_end");
    }

    @Test
    void serviceReportsAConstraintRejectionAsAnOverlap() {
        insert("Dr Brown", "10:00", "10:30", "CONFIRMED");
        // Blind the Java overlap check so the insert reaches the database constraint.
        doReturn(false).when(appointmentRepository)
                .existsByClinicianNameAndStartTimeLessThanAndEndTimeGreaterThanAndStatusNot(
                        any(), any(), any(), any());

        AppointmentDTO overlapping = new AppointmentDTO(
                "Sara Khan", "Dr Brown", at("10:15"), at("10:45"), new BigDecimal("80.00"));

        assertThatThrownBy(() -> clinicService.scheduleAppointment(overlapping))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Appointment overlaps with an existing active appointment for this clinician.");
        assertThat(count()).isEqualTo(1);
    }

    private UUID insert(String clinician, String start, String end, String status) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO appointments (id, patient_name, clinician_name, start_time, end_time, fee, status)
                VALUES (?, 'Test Patient', ?, ?, ?, 50.00, ?)
                """, id, clinician, at(start), at(end), status);
        return id;
    }

    private static LocalDateTime at(String time) {
        return LocalDateTime.parse("2027-03-01T" + time);
    }

    private int count() {
        return jdbc.queryForObject("SELECT count(*) FROM appointments", Integer.class);
    }
}
