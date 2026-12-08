package com.abdimaalik.clinic.repository;

import java.time.LocalDateTime;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.abdimaalik.clinic.domain.Appointment;
import com.abdimaalik.clinic.domain.AppointmentStatus;

public interface AppointmentRepository extends JpaRepository<Appointment, UUID> {

    /**
     * Takes a PostgreSQL transaction-scoped advisory lock keyed on the clinician.
     * Concurrent bookings for the same clinician queue here until the holder commits,
     * so the overlap check and the insert cannot interleave. Released automatically
     * at commit/rollback; bookings for different clinicians do not block each other.
     */
    @Query(value = "SELECT 1 FROM (SELECT pg_advisory_xact_lock(hashtext(:clinicianName))) AS lock",
            nativeQuery = true)
    Integer lockClinicianSchedule(@Param("clinicianName") String clinicianName);

    boolean existsByClinicianNameAndStartTimeLessThanAndEndTimeGreaterThanAndStatusNot(
            String clinicianName,
            LocalDateTime newEnd,
            LocalDateTime newStart,
            AppointmentStatus status
    );

    Page<Appointment> findByStatus(AppointmentStatus status, Pageable pageable);

    Page<Appointment> findByClinicianNameContainingIgnoreCase(String clinicianName, Pageable pageable);

    Page<Appointment> findByPatientNameContainingIgnoreCase(String patientName, Pageable pageable);

    Page<Appointment> findByClinicianNameContainingIgnoreCaseAndStatus(
            String clinicianName,
            AppointmentStatus status,
            Pageable pageable
    );

    Page<Appointment> findByPatientNameContainingIgnoreCaseAndStatus(
            String patientName,
            AppointmentStatus status,
            Pageable pageable
    );
}