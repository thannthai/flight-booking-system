-- Correctness invariants. Every row returned is a violation; lt.sh invariants fails if any query returns rows.
-- 1. A seat never has two active tickets (PENDING/ISSUED on a PENDING/COMPLETED booking).
SELECT 'double_booked_seat' AS violation, t.flight_seat_id AS id, count(*) AS n
FROM tickets t JOIN booking b ON b.id = t.booking_id
WHERE t.flight_seat_id IS NOT NULL AND t.status IN ('PENDING','ISSUED') AND b.status IN ('PENDING','COMPLETED')
GROUP BY t.flight_seat_id HAVING count(*) > 1;
-- 2. A BOOKED seat has exactly one active ticket.
SELECT 'booked_seat_without_one_active_ticket', s.id, count(t.id)
FROM flight_seats s
LEFT JOIN (SELECT t.* FROM tickets t JOIN booking b ON b.id = t.booking_id
           WHERE t.status IN ('PENDING','ISSUED') AND b.status IN ('PENDING','COMPLETED')) t
       ON t.flight_seat_id = s.id
WHERE s.status = 'BOOKED' GROUP BY s.id HAVING count(t.id) <> 1;
-- 3. An active ticket's seat is BOOKED (a freed seat must not keep a live ticket).
SELECT 'active_ticket_on_non_booked_seat', t.id, 1
FROM tickets t JOIN booking b ON b.id = t.booking_id JOIN flight_seats s ON s.id = t.flight_seat_id
WHERE t.status IN ('PENDING','ISSUED') AND b.status IN ('PENDING','COMPLETED') AND s.status <> 'BOOKED';
-- 4. Cancelled bookings keep no pending ticket.
SELECT 'cancelled_booking_with_pending_ticket', t.id, 1
FROM tickets t JOIN booking b ON b.id = t.booking_id WHERE b.status = 'CANCELLED' AND t.status = 'PENDING';
-- 5. HELD seats carry an owner and a deadline; non-HELD seats carry neither.
SELECT 'held_seat_missing_owner_or_deadline', id, 1 FROM flight_seats
WHERE status = 'HELD' AND (held_by_user IS NULL OR held_until IS NULL);
SELECT 'non_held_seat_with_hold_fields', id, 1 FROM flight_seats
WHERE status <> 'HELD' AND (held_by_user IS NOT NULL OR held_until IS NOT NULL);
-- 6. At most one live PENDING payment per booking is enforced by index; none expected in these runs.
