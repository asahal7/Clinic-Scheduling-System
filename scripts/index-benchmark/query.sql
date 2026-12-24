-- The SQL behind GET /appointments?patientName=sara khan 12
EXPLAIN (ANALYZE, BUFFERS)
SELECT * FROM appointments
WHERE upper(patient_name) LIKE upper('%sara khan 12%') ESCAPE '\'
ORDER BY start_time
LIMIT 10;
