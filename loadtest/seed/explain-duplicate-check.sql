-- The statement Hibernate generates for TicketRepository.existsActiveBookingForPassenger (shape verified in
-- pg_stat_statements). A new passenger (no match) is the common case; a duplicate (match) the rare one.
\echo '=== passenger with no earlier booking on this flight (typical) ==='
EXPLAIN (ANALYZE, BUFFERS, TIMING OFF)
select count(t.id) > 0 from tickets t join booking b on b.id = t.booking_id join booking_legs bl on bl.id = t.booking_leg_id
join passenger_documents pd on pd.passenger_id = t.passenger_id
where bl.flight_id = 7 and pd.identity_type = 'CITIZEN_ID' and lower(trim(pd.identity_number)) = lower(trim('999999999999'))
  and b.status in ('PENDING', 'COMPLETED');
\echo '=== duplicate passenger ==='
EXPLAIN (ANALYZE, BUFFERS, TIMING OFF)
select count(t.id) > 0 from tickets t join booking b on b.id = t.booking_id join booking_legs bl on bl.id = t.booking_leg_id
join passenger_documents pd on pd.passenger_id = t.passenger_id
where bl.flight_id = 1 + 100001 % 200 and pd.identity_type = 'CITIZEN_ID' and lower(trim(pd.identity_number)) = lower(trim('100000100001'))
  and b.status in ('PENDING', 'COMPLETED');
