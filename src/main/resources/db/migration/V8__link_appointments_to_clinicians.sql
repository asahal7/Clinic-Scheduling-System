-- "Dr Brown", "dr brown" and "Dr.  Brown" are one person: ignore case, dots and extra spaces.
CREATE FUNCTION clinician_key(name TEXT) RETURNS TEXT
    LANGUAGE sql IMMUTABLE STRICT
    RETURN lower(trim(regexp_replace(name, '[.\s]+', ' ', 'g')));

-- No two clinicians may differ only by spelling. Also makes the lookup fast.
CREATE UNIQUE INDEX clinicians_key_idx ON clinicians (clinician_key(name));

-- Give existing appointments the official spelling.
UPDATE appointments a
SET clinician_name = c.name
FROM clinicians c
WHERE clinician_key(a.clinician_name) = clinician_key(c.name)
  AND a.clinician_name <> c.name;

-- From now on an appointment must belong to a real clinician. If an old row names somebody
-- unknown, this fails and changes nothing, rather than guessing who was meant.
-- Renaming a clinician renames them on their appointments too.
ALTER TABLE appointments
    ADD CONSTRAINT appointments_clinician_fk
    FOREIGN KEY (clinician_name) REFERENCES clinicians (name) ON UPDATE CASCADE;
