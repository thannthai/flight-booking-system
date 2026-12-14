-- countLiveHoldsByUserExcluding with many live holds in the table.
\echo '=== live holds of one user ==='
EXPLAIN (ANALYZE, BUFFERS, TIMING OFF)
select count(fs.id) from flight_seats fs where fs.status = 'HELD' and fs.held_by_user = 5 and fs.held_until > clock_timestamp() and fs.id not in (1, 2);
