package com.abdimaalik.clinic.service;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.UUID;

import org.springframework.cache.annotation.CachePut;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.abdimaalik.clinic.domain.Appointment;
import com.abdimaalik.clinic.domain.AppointmentStatus;
import com.abdimaalik.clinic.dto.AppointmentDTO;
import com.abdimaalik.clinic.dto.AppointmentResponseDTO;
import com.abdimaalik.clinic.messaging.AppointmentBookedEvent;
import com.abdimaalik.clinic.messaging.OutboxRepository;
import com.abdimaalik.clinic.repository.AppointmentRepository;
import com.abdimaalik.clinic.repository.ClinicianRepository;

@Service
public class ClinicService {

    /** PostgreSQL "exclusion_violation"; appointments_no_overlap is the table's only exclusion constraint. */
    private static final String EXCLUSION_VIOLATION = "23P01";
    private static final String OVERLAP_MESSAGE =
            "Appointment overlaps with an existing active appointment for this clinician.";

    private final AppointmentRepository appointmentRepository;
    private final ClinicianRepository clinicianRepository;
    private final OutboxRepository outbox;

    public ClinicService(AppointmentRepository appointmentRepository, ClinicianRepository clinicianRepository,
                         OutboxRepository outbox) {
        this.appointmentRepository = appointmentRepository;
        this.clinicianRepository = clinicianRepository;
        this.outbox = outbox;
    }

    @Cacheable(value = "appointments", key = "#appointmentId")
    public AppointmentResponseDTO getAppointmentById(UUID appointmentId) {
        System.out.println("Fetching appointment from database...");
        return toResponseDTO(getAppointmentOrThrow(appointmentId));
    }

    @Transactional
    public AppointmentResponseDTO scheduleAppointment(AppointmentDTO dto) {
        validateAppointment(dto);
        // Everything below uses the official spelling, so "dr brown" and "Dr Brown" share one lock and one diary.
        String clinicianName = clinicianRepository.findOfficialName(dto.getClinicianName())
                .orElseThrow(() -> new IllegalArgumentException(
                        "We don't have a clinician called \"" + dto.getClinicianName().trim() + "\"."));
        // The exclusion constraint already makes double booking impossible. The lock is kept
        // because concurrent inserts into it can deadlock; queueing per clinician avoids that.
        appointmentRepository.lockClinicianSchedule(clinicianName);
        validateNoOverlap(clinicianName, dto);

        Appointment appointment = new Appointment();
        appointment.setId(UUID.randomUUID());
        appointment.setPatientName(dto.getPatientName().trim());
        appointment.setPatientEmail(trimToNull(dto.getPatientEmail()));
        appointment.setClinicianName(clinicianName);
        appointment.setStartTime(dto.getStartTime());
        appointment.setEndTime(dto.getEndTime());
        appointment.setFee(dto.getFee());
        appointment.setStatus(AppointmentStatus.CONFIRMED);

        insertAppointment(appointment);
        // Same transaction as the booking: both are saved, or neither is.
        outbox.add(AppointmentBookedEvent.TYPE, new AppointmentBookedEvent(
                appointment.getId(),
                appointment.getPatientName(),
                appointment.getPatientEmail(),
                appointment.getClinicianName(),
                appointment.getStartTime(),
                appointment.getEndTime()
        ));

        return toResponseDTO(appointment);
    }

    @CachePut(value = "appointments", key = "#appointmentId")
    public AppointmentResponseDTO cancelAppointment(UUID appointmentId) {
        Appointment appointment = getAppointmentOrThrow(appointmentId);

        if (appointment.getStatus() == AppointmentStatus.COMPLETED) {
            throw new IllegalStateException("Completed appointments cannot be cancelled.");
        }

        if (appointment.getStatus() == AppointmentStatus.CANCELLED) {
            throw new IllegalStateException("Appointment is already cancelled.");
        }

        if (appointment.getStatus() == AppointmentStatus.NO_SHOW) {
            throw new IllegalStateException("No-show appointments cannot be cancelled.");
        }

        appointment.setStatus(AppointmentStatus.CANCELLED);
        return toResponseDTO(appointmentRepository.save(appointment));
    }

    @CachePut(value = "appointments", key = "#appointmentId")
    public AppointmentResponseDTO completeAppointment(UUID appointmentId) {
        Appointment appointment = getAppointmentOrThrow(appointmentId);

        if (appointment.getStatus() == AppointmentStatus.CANCELLED) {
            throw new IllegalStateException("Cancelled appointments cannot be completed.");
        }

        if (appointment.getStatus() == AppointmentStatus.NO_SHOW) {
            throw new IllegalStateException("No-show appointments cannot be completed.");
        }

        if (appointment.getStatus() == AppointmentStatus.COMPLETED) {
            throw new IllegalStateException("Appointment is already completed.");
        }

        appointment.setStatus(AppointmentStatus.COMPLETED);
        return toResponseDTO(appointmentRepository.save(appointment));
    }

    @CachePut(value = "appointments", key = "#appointmentId")
    public AppointmentResponseDTO markNoShow(UUID appointmentId) {
        Appointment appointment = getAppointmentOrThrow(appointmentId);

        if (appointment.getStatus() == AppointmentStatus.CANCELLED) {
            throw new IllegalStateException("Cancelled appointments cannot be marked as no-show.");
        }

        if (appointment.getStatus() == AppointmentStatus.COMPLETED) {
            throw new IllegalStateException("Completed appointments cannot be marked as no-show.");
        }

        if (appointment.getStatus() == AppointmentStatus.NO_SHOW) {
            throw new IllegalStateException("Appointment is already marked as no-show.");
        }

        appointment.setStatus(AppointmentStatus.NO_SHOW);
        return toResponseDTO(appointmentRepository.save(appointment));
    }

    public Page<AppointmentResponseDTO> getAppointments(String clinicianName,
                                                        String patientName,
                                                        AppointmentStatus status,
                                                        Pageable pageable) {
        Page<Appointment> appointments;
        if (clinicianName != null) {
            // A full name in any spelling finds that clinician; part of a name still works as a search.
            clinicianName = clinicianRepository.findOfficialName(clinicianName).orElse(clinicianName);
        }

        if (clinicianName != null && !clinicianName.isBlank() && status != null) {
            appointments = appointmentRepository.findByClinicianNameContainingIgnoreCaseAndStatus(
                    clinicianName.trim(),
                    status,
                    pageable
            );
        } else if (patientName != null && !patientName.isBlank() && status != null) {
            appointments = appointmentRepository.findByPatientNameContainingIgnoreCaseAndStatus(
                    patientName.trim(),
                    status,
                    pageable
            );
        } else if (clinicianName != null && !clinicianName.isBlank()) {
            appointments = appointmentRepository.findByClinicianNameContainingIgnoreCase(
                    clinicianName.trim(),
                    pageable
            );
        } else if (patientName != null && !patientName.isBlank()) {
            appointments = appointmentRepository.findByPatientNameContainingIgnoreCase(
                    patientName.trim(),
                    pageable
            );
        } else if (status != null) {
            appointments = appointmentRepository.findByStatus(status, pageable);
        } else {
            appointments = appointmentRepository.findAll(pageable);
        }

        return appointments.map(this::toResponseDTO);
    }

    private Appointment getAppointmentOrThrow(UUID appointmentId) {
        return appointmentRepository.findById(appointmentId)
                .orElseThrow(() -> new IllegalArgumentException("Appointment not found: " + appointmentId));
    }

    private void validateAppointment(AppointmentDTO dto) {
        if (dto == null) {
            throw new IllegalArgumentException("Appointment request must not be null.");
        }

        if (dto.getPatientName() == null || dto.getPatientName().isBlank()) {
            throw new IllegalArgumentException("Patient name must not be blank.");
        }

        String patientEmail = trimToNull(dto.getPatientEmail());
        if (patientEmail != null && !patientEmail.matches("[^@\\s]+@[^@\\s]+")) {
            throw new IllegalArgumentException("Patient email is not a valid email address.");
        }

        if (dto.getClinicianName() == null || dto.getClinicianName().isBlank()) {
            throw new IllegalArgumentException("Clinician name must not be blank.");
        }

        if (dto.getStartTime() == null) {
            throw new IllegalArgumentException("Start time must not be null.");
        }

        if (dto.getEndTime() == null) {
            throw new IllegalArgumentException("End time must not be null.");
        }

        if (!dto.getStartTime().isBefore(dto.getEndTime())) {
            throw new IllegalArgumentException("Start time must be before end time.");
        }

        if (dto.getFee() == null) {
            throw new IllegalArgumentException("Fee must not be null.");
        }

        if (dto.getFee().compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Fee must be greater than zero.");
        }
    }

    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private void validateNoOverlap(String clinicianName, AppointmentDTO dto) {
        boolean overlaps =
                appointmentRepository.existsByClinicianNameAndStartTimeLessThanAndEndTimeGreaterThanAndStatusNot(
                        clinicianName,
                        dto.getEndTime(),
                        dto.getStartTime(),
                        AppointmentStatus.CANCELLED
                );

        if (overlaps) {
            throw new IllegalArgumentException(OVERLAP_MESSAGE);
        }
    }

    /**
     * Flushes now rather than at commit, so a rejection by the database's exclusion
     * constraint surfaces here and gives the same response as the overlap check.
     */
    private void insertAppointment(Appointment appointment) {
        try {
            appointmentRepository.saveAndFlush(appointment);
        } catch (DataIntegrityViolationException ex) {
            // Hibernate leaves the constraint name empty for exclusion constraints, so check the SQL state.
            if (ex.getMostSpecificCause() instanceof SQLException cause
                    && EXCLUSION_VIOLATION.equals(cause.getSQLState())) {
                throw new IllegalArgumentException(OVERLAP_MESSAGE, ex);
            }
            throw ex;
        }
    }

    private AppointmentResponseDTO toResponseDTO(Appointment appointment) {
        return new AppointmentResponseDTO(
                appointment.getId(),
                appointment.getPatientName(),
                appointment.getClinicianName(),
                appointment.getStartTime(),
                appointment.getEndTime(),
                appointment.getFee(),
                appointment.getStatus()
        );
    }
}