-- Fake data only: 200 clinicians x 500 days x 5 active slots = 500,000 active
-- appointments, plus 50,000 cancelled ones. Slots never overlap per clinician,
-- so the exclusion constraint accepts them.
SELECT setseed(0.42);

INSERT INTO appointments (id, patient_name, clinician_name, start_time, end_time, fee, status)
SELECT gen_random_uuid(),
       (ARRAY['Alice','Ali','Sara','John','Diana','Omar','Grace','Noah','Priya','Tom',
              'Leila','Marcus','Chloe','Yusuf','Hannah','Ben','Amina','Lucas','Zara','Ivan'])[1 + floor(random() * 20)::int]
       || ' ' ||
       (ARRAY['Johnson','Hassan','Khan','Smith','White','Carter','Green','Patel','Okafor','Murphy',
              'Nowak','Silva','Chen','Ahmed','Brown','Evans','Kaur','Rossi','Lopez','Novak'])[1 + floor(random() * 20)::int]
       || ' ' || (1 + floor(random() * 500)::int),
       'Dr Seed ' || c,
       day + slot * interval '1 hour',
       day + slot * interval '1 hour' + interval '30 minutes',
       50.00,
       'CONFIRMED'
FROM generate_series(1, 200) AS c,
     generate_series(timestamp '2026-01-01', timestamp '2026-01-01' + interval '499 days', interval '1 day') AS day,
     generate_series(9, 13) AS slot;

INSERT INTO appointments (id, patient_name, clinician_name, start_time, end_time, fee, status)
SELECT gen_random_uuid(), patient_name, clinician_name, start_time, end_time, fee, 'CANCELLED'
FROM (SELECT * FROM appointments LIMIT 50000) AS a;

VACUUM ANALYZE appointments;
