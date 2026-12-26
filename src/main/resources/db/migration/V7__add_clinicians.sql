-- Who works at the clinic, so a request for "a physio" can be matched to people. All fake.
-- appointments.clinician_name is still free text, so this is not a foreign key yet:
-- existing rows and POST /appointments may use names that are not in this table.
CREATE TABLE clinicians (
    name VARCHAR(255) PRIMARY KEY,
    specialty VARCHAR(30) NOT NULL CHECK (specialty IN
        ('GENERAL_PRACTICE', 'PHYSIOTHERAPY', 'DERMATOLOGY', 'DENTISTRY', 'OPTOMETRY')),
    consultation_fee DECIMAL(10,2) NOT NULL CHECK (consultation_fee > 0)
);

INSERT INTO clinicians (name, specialty, consultation_fee) VALUES
    ('Dr Smith', 'GENERAL_PRACTICE', 75.00),
    ('Dr Brown', 'GENERAL_PRACTICE', 75.00),
    ('Dr Adams', 'DERMATOLOGY', 120.00),
    ('Dr Patel', 'DENTISTRY', 90.00),
    ('Priya Shah', 'PHYSIOTHERAPY', 60.00),
    ('Tom Evans', 'PHYSIOTHERAPY', 60.00),
    ('Grace Okafor', 'OPTOMETRY', 45.00);
