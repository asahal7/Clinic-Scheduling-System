package com.abdimaalik.clinic.booking;

import java.util.Arrays;
import java.util.stream.Collectors;

/** Same names as the CHECK constraint on clinicians.specialty. */
public enum Specialty {
    GENERAL_PRACTICE("GP"),
    PHYSIOTHERAPY("physiotherapist"),
    DERMATOLOGY("dermatologist"),
    DENTISTRY("dentist"),
    OPTOMETRY("optometrist");

    private final String label;

    Specialty(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    static String allLabels() {
        return Arrays.stream(values()).map(Specialty::label).collect(Collectors.joining(", "));
    }
}
