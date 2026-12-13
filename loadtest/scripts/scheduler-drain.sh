#!/usr/bin/env bash
# Measures how quickly the payment-expiry scheduler (50 bookings per run, once a minute, 90 s grace) frees seats.
# 1. create N unpaid PENDING bookings; 2. backdate every payment deadline past the grace period;
# 3. sample the PENDING count and the BOOKED seat count every 15 s until both reach 0.
set -euo pipefail
cd "$(dirname "$0")/.."
N=${N:-600}
./lt.sh reset >/dev/null
./lt.sh run seed-pending.js "N=$N" | grep -E "^checks|^iterations|k6 exit"
q() { ./lt.sh psql -Atc "$1"; }
echo "PENDING bookings created: $(q "SELECT count(*) FROM booking WHERE status='PENDING'")"
q "UPDATE booking SET payment_deadline = now() - interval '10 minutes' WHERE status='PENDING'" >/dev/null
start=$(date +%s)
echo "deadlines backdated; sampling every 15 s (scheduler fires at second 0 of each minute)"
echo "elapsed_s pending_bookings booked_seats"
while :; do
  pending=$(q "SELECT count(*) FROM booking WHERE status='PENDING'")
  booked=$(q "SELECT count(*) FROM flight_seats WHERE status='BOOKED'")
  echo "$(( $(date +%s) - start )) $pending $booked"
  [ "$pending" = 0 ] && [ "$booked" = 0 ] && break
  [ $(( $(date +%s) - start )) -gt 1800 ] && { echo "gave up after 30 min"; break; }
  sleep 15
done
echo "drained $N bookings in $(( $(date +%s) - start )) s"
./lt.sh invariants
