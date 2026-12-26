package com.abdimaalik.clinic.repository;

import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class ClinicianRepository {

    private final JdbcTemplate jdbc;

    public ClinicianRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The official spelling, so "dr. brown" gives "Dr Brown". Empty if there is no such clinician. */
    public Optional<String> findOfficialName(String name) {
        return jdbc.queryForList(
                "SELECT name FROM clinicians WHERE clinician_key(name) = clinician_key(?)", String.class, name)
                .stream().findFirst();
    }
}
