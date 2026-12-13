// Creates N PENDING bookings (each on its own seat) and leaves them unpaid. Used by scripts/scheduler-drain.sh to
// measure how fast the expiry scheduler releases seats once their payment deadlines have passed.
// Run: ./lt.sh run seed-pending.js N=600
import { check } from 'k6';
import exec from 'k6/execution';
import { summaryStats, loginMany, seatMap, holdSeats, createBooking, report, markStart, markEnd } from './lib.js';

const N = parseInt(__ENV.N || '600', 10);
const VUS = Math.min(50, N);

export const options = {
  summaryTrendStats: summaryStats,
  setupTimeout: '600s',
  scenarios: { seed: { executor: 'shared-iterations', vus: VUS, iterations: N, maxDuration: '10m' } },
  thresholds: { checks: ['rate==1'] },
};

export function setup() {
  const tokens = loginMany(Math.min(N, 1000));
  const flights = Math.ceil(N / 180) + 1;
  const seats = [];
  for (let f = 1; f <= flights; f++) {
    seatMap(f, tokens[0]).json('data.seats').forEach((s) => { if (s.status === 'AVAILABLE') seats.push([f, s.id]); });
  }
  if (seats.length < N) throw new Error('not enough free seats; run ./lt.sh reset');
  markStart();
  return { tokens, seats };
}

export default function (d) {
  const i = exec.scenario.iterationInTest;
  const token = d.tokens[i % d.tokens.length];
  const [flightId, seatId] = d.seats[i];
  const hold = holdSeats(token, [seatId]);
  check(hold, { 'hold 200': (r) => r.status === 200 });
  const b = createBooking(token, flightId, seatId);
  check(b, { 'booking 201': (r) => r.status === 201 });
}

export function teardown() { markEnd(); }
export function handleSummary(data) { return report(data); }
