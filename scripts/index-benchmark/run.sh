#!/usr/bin/env bash
# Shows EXPLAIN ANALYZE for the patient search before and after the V5 index.
# Uses its own database (never clinic_db) and drops it at the end.
set -euo pipefail
cd "$(dirname "$0")"
export PGHOST="${PGHOST:-localhost}"
DB=clinic_index_benchmark
MIGRATIONS=../../src/main/resources/db/migration
sql() { psql -d "$DB" -X -q -v ON_ERROR_STOP=1 "$@"; }

createdb "$DB"   # stops here if it already exists
trap 'dropdb "$DB"' EXIT

for v in 1 2 3; do sql -f "$MIGRATIONS"/V${v}__*.sql; done
echo "Seeding 550,000 fake appointments..."
sql -o /dev/null -f seed.sql
# After seeding: building the constraint's index once is much faster than
# checking it for every inserted row, and still verifies all the data.
sql -f "$MIGRATIONS"/V4__*.sql -c "ANALYZE appointments"

measure() {
    echo; echo "=== $1"
    sql -f query.sql
    echo "Execution time of 9 more runs (ms), sorted:"
    for _ in 1 2 3 4 5 6 7 8 9; do sql -At -f query.sql | sed -n 's/^Execution Time: \(.*\) ms/\1/p'; done | sort -n | xargs
}

measure "BEFORE index"
sql -f "$MIGRATIONS"/V5__*.sql -c "ANALYZE appointments"
measure "AFTER index"
sql -At -c "SELECT 'Index size: ' || pg_size_pretty(pg_relation_size('appointments_patient_name_trgm_idx'))"
