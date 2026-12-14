-- Production-like volume for EXPLAIN: :n bookings, each with one leg, one passenger, one document, one ticket.
-- Run only against the isolated load-test database (lt.sh psql -v n=100000 -f -).
\set ON_ERROR_STOP on
BEGIN;
INSERT INTO booking(pnr,user_id,trip_type,base_amount,tax_amount,discount_amount,total_amount,status,payment_deadline)
SELECT 'X'||g, 1 + g % 1000, 'ONE_WAY', 1, 0, 0, 1, (ARRAY['PENDING','COMPLETED','CANCELLED'])[1 + g % 3], now() + interval '1 hour'
FROM generate_series(1, :n) g;
INSERT INTO passengers(user_id, full_name, date_of_birth, gender) SELECT 1 + g % 1000, 'P' || g, DATE '1990-01-01', 'MALE' FROM generate_series(1, :n) g;
INSERT INTO passenger_documents(passenger_id, identity_type, identity_number)
SELECT id, 'CITIZEN_ID', (100000000000 + id)::text FROM passengers;
INSERT INTO booking_legs(booking_id, flight_id, leg_order, direction) SELECT id, 1 + id % 200, 1, 'OUTBOUND' FROM booking;
INSERT INTO tickets(booking_id, booking_leg_id, passenger_id, passenger_type, price, status)
SELECT b.id, bl.id, b.id, 'ADULT', 1, 'PENDING' FROM booking b JOIN booking_legs bl ON bl.booking_id = b.id;
COMMIT;
ANALYZE;
SELECT (SELECT count(*) FROM booking) AS bookings, (SELECT count(*) FROM passenger_documents) AS documents, (SELECT count(*) FROM tickets) AS tickets;
