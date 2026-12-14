-- Between runs: drop all bookings and free every seat. Users/flights stay. (Redis is flushed by lt.sh.)
-- Only rows that differ are rewritten, and the table is vacuumed afterwards, so autovacuum does not spend the
-- measured run cleaning up 36 000 dead seat rows on PostgreSQL's two CPUs.
\set ON_ERROR_STOP on
BEGIN;
TRUNCATE passengers, passenger_documents, booking, booking_legs, tickets, add_on_services,
         payments, notifications, audit_logs RESTART IDENTITY CASCADE;
UPDATE flight_seats SET status = 'AVAILABLE', held_until = NULL, held_by_user = NULL
 WHERE status <> 'AVAILABLE' OR held_until IS NOT NULL OR held_by_user IS NOT NULL;
COMMIT;
VACUUM (ANALYZE) flight_seats;
ANALYZE;
