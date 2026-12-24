-- btree_gist lets a GiST index compare plain values (clinician_name) with "=",
-- alongside the range overlap operator "&&".
CREATE EXTENSION IF NOT EXISTS btree_gist;

-- Hibernate's ddl-auto=update had widened this column on some databases.
ALTER TABLE appointments ALTER COLUMN status TYPE VARCHAR(20);

-- An empty range (start = end) overlaps nothing, so it would slip past the
-- exclusion constraint below.
ALTER TABLE appointments
    ADD CONSTRAINT appointments_start_before_end CHECK (start_time < end_time);

-- Two active appointments for one clinician can never overlap, whichever code
-- path writes them. '[)' excludes the end, so 10:00-10:30 and 10:30-11:00 both
-- fit. Cancelled appointments are not in the index, so they never block a slot.
ALTER TABLE appointments
    ADD CONSTRAINT appointments_no_overlap
    EXCLUDE USING gist (
        clinician_name WITH =,
        tsrange(start_time, end_time, '[)') WITH &&
    ) WHERE (status <> 'CANCELLED');
