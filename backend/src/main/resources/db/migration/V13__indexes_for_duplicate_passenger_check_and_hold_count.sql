-- Migration V13: indexes for two statements that scaled with table size instead of with the rows they return.
-- Measured with EXPLAIN (ANALYZE) on 100 000 bookings (loadtest/seed/explain-*.sql):
--   duplicate passenger check at booking creation: Seq Scan on passenger_documents, 26.8 ms -> 0.22 ms
--   live holds per user (hold limit check):        scan of every live hold, 4.5 ms -> 0.20 ms
-- No data or constraint changes; indexes only.

-- TicketRepository.existsActiveBookingForPassenger filters on identity_type and LOWER(TRIM(identity_number)).
-- V5 dropped the unique index on identity_number, and a plain index could not serve LOWER(TRIM(...)) anyway.
-- The expression must stay lower(btrim(...)): PostgreSQL stores TRIM(BOTH FROM x) as btrim(x), which is what
-- Hibernate's generated SQL resolves to.
CREATE INDEX IF NOT EXISTS idx_passenger_documents_identity
    ON passenger_documents (identity_type, (lower(btrim(identity_number))));

-- The same statement then reaches the passenger's tickets (previously a sequential scan of tickets).
CREATE INDEX IF NOT EXISTS idx_tickets_passenger_id ON tickets (passenger_id);

-- FlightSeatRepository.countLiveHoldsByUserExcluding: only live holds of one user matter, but the existing
-- partial index is keyed by held_until and so reads every live hold in the system.
CREATE INDEX IF NOT EXISTS idx_flight_seats_held_by_user ON flight_seats (held_by_user) WHERE status = 'HELD';
