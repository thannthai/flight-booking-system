-- Rebuilds the load-test data set. Run only against the isolated flightlt stack (see lt.sh seed).
-- psql variables: users (count), flights (count), hash (bcrypt of the throwaway password).
\set ON_ERROR_STOP on
BEGIN;

TRUNCATE users, airlines, aircrafts, flights, flight_seats, passengers, passenger_documents,
         booking, booking_legs, tickets, add_on_services, payments, notifications, audit_logs
         RESTART IDENTITY CASCADE;

INSERT INTO airlines (code, name, free_baggage, extra_baggage_fee)
VALUES ('LT', 'Load Test Air', true, 0);

INSERT INTO aircrafts (airline_code_id, model, total_seats, business_seats, economy_seats, registration_no)
SELECT a.id, 'LT-180', 180, 12, 168, 'LT-AC-' || g
FROM airlines a, generate_series(1, :flights + 1) g
WHERE a.code = 'LT';

-- Browse/funnel flights LT0001..LT<flights>, spread over days 1-7, rotating SGN/HAN/DAD pairs.
-- LT9000 is the dedicated last-seat-race flight.
INSERT INTO flights (flight_no, airline_code_id, aircraft_id, origin_iata_id, dest_iata_id,
                     departure_time, arrival_time, status, base_price, source)
SELECT CASE WHEN g = :flights + 1 THEN 'LT9000' ELSE 'LT' || lpad(g::text, 4, '0') END,
       (SELECT id FROM airlines WHERE code = 'LT'),
       (SELECT id FROM aircrafts WHERE registration_no = 'LT-AC-' || g),
       (SELECT id FROM airports WHERE iata_code = (ARRAY['SGN','HAN','DAD'])[1 + g % 3]),
       (SELECT id FROM airports WHERE iata_code = (ARRAY['HAN','DAD','SGN'])[1 + g % 3]),
       date_trunc('day', now()) + ((1 + g % 7) || ' days')::interval + ((6 + g % 12) || ' hours')::interval,
       date_trunc('day', now()) + ((1 + g % 7) || ' days')::interval + ((8 + g % 12) || ' hours')::interval,
       'SCHEDULED', 1000000, 'MANUAL'
FROM generate_series(1, :flights + 1) g;

-- 30 rows x A-F = 180 seats per flight; rows 1-2 business.
INSERT INTO flight_seats (flight_id, seat_no, cabin_class, status, price)
SELECT f.id, r || l,
       CASE WHEN r <= 2 THEN 'BUSINESS' ELSE 'ECONOMY' END,
       'AVAILABLE',
       CASE WHEN r <= 2 THEN 2500000 ELSE 1200000 END
FROM flights f, generate_series(1, 30) r, unnest(ARRAY['A','B','C','D','E','F']) l;

INSERT INTO users (email, password_hash, full_name, phone, role)
SELECT 'lt_user_' || g || '@loadtest.local', :'hash', 'Load Test User ' || g,
       '09' || lpad(g::text, 8, '0'), 'ROLE_USER'
FROM generate_series(1, :users) g;

COMMIT;
ANALYZE;
SELECT (SELECT count(*) FROM users) AS users, (SELECT count(*) FROM flights) AS flights,
       (SELECT count(*) FROM flight_seats) AS seats;
