-- Patient search runs: upper(patient_name) LIKE upper('%text%').
-- A B-tree cannot serve a leading wildcard; a trigram index can, because it
-- indexes every 3-letter piece of the name. The expression must match the query.
CREATE EXTENSION IF NOT EXISTS pg_trgm;

CREATE INDEX appointments_patient_name_trgm_idx
    ON appointments USING gin (upper(patient_name) gin_trgm_ops);
