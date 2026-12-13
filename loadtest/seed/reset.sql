-- Between runs: drop all bookings and free every seat. Users/flights stay. (Redis is flushed by lt.sh.)
\set ON_ERROR_STOP on
BEGIN;
TRUNCATE passengers, passenger_documents, booking, booking_legs, tickets, add_on_services,
         payments, notifications, audit_logs RESTART IDENTITY CASCADE;
UPDATE flight_seats SET status = 'AVAILABLE', held_until = NULL, held_by_user = NULL;
COMMIT;
