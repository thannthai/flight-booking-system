// Last-seat race: N distinct users try to hold the SAME seat at the same instant, repeated for ROUNDS different seats
// inside one run (one run = ROUNDS independent trials of the invariant).
// Pass criteria, enforced as thresholds:
//   per round exactly one winner, and every other contender refused cleanly (409 SEAT_HELD / SEAT_NOT_AVAILABLE);
//   no 5xx, no timeout, no other status;
//   afterwards an independent read of the seat map shows each contested seat HELD.
// With HOLD_TTL set (must equal the backend's LT_HOLD_TTL) one extra seat also goes through
//   p2  after the hold expires the seat re-opens to exactly one new winner
//   p3  that winner books it while everyone else keeps being refused
//   p4  once BOOKED nobody can hold it again.
// Run: ./lt.sh reset && ./lt.sh run last-seat-race.js VUS=1000 ROUNDS=10
//      ./lt.sh restart-backend LT_HOLD_TTL=10 && ./lt.sh reset && ./lt.sh run last-seat-race.js VUS=200 ROUNDS=3 HOLD_TTL=10
import { check } from 'k6';
import { Counter } from 'k6/metrics';
import { summaryStats, loginMany, holdSeats, errorCode, seatMap, createBooking, waitUntil, report, markStart, markEnd } from './lib.js';

const VUS = parseInt(__ENV.VUS || '200', 10);
const ROUNDS = parseInt(__ENV.ROUNDS || '5', 10);
const HOLD_TTL = __ENV.HOLD_TTL ? parseInt(__ENV.HOLD_TTL, 10) : 0;
const GAP_MS = parseInt(__ENV.GAP_MS || String(Math.max(3000, VUS * 5)), 10);
const RACE_FLIGHT_ID = parseInt(__ENV.RACE_FLIGHT_ID || '201', 10);
const outcome = new Counter('race_outcome');
const TOTAL_P1 = ROUNDS + (HOLD_TTL ? 1 : 0); // the expiry seat also races once in p1
const phases = HOLD_TTL ? ['p1', 'p2', 'p3', 'p4'] : ['p1'];

const thresholds = { checks: ['rate==1'] };
phases.forEach((p) => {
  const winners = p === 'p1' ? TOTAL_P1 : p === 'p2' ? 1 : 0;
  const losers = p === 'p1' ? TOTAL_P1 * (VUS - 1) : p === 'p4' ? VUS : VUS - 1;
  thresholds[`race_outcome{phase:${p},outcome:winner}`] = [`count==${winners}`];
  thresholds[`race_outcome{phase:${p},outcome:loser}`] = [`count==${losers}`];
  thresholds[`race_outcome{phase:${p},outcome:unexpected}`] = ['count==0'];
});
if (HOLD_TTL) thresholds['race_outcome{phase:p3,outcome:booked}'] = ['count==1'];
thresholds['http_req_duration{name:hold-seats}'] = ['max>=0']; // surface in summary

export const options = {
  summaryTrendStats: summaryStats,
  setupTimeout: '900s',
  scenarios: { race: { executor: 'per-vu-iterations', vus: VUS, iterations: 1, maxDuration: '20m' } },
  thresholds,
};

export function setup() {
  const tokens = loginMany(VUS);
  const map = seatMap(RACE_FLIGHT_ID, tokens[0]);
  if (map.json('data.flightNo') !== 'LT9000') throw new Error('race flight LT9000 not found; set RACE_FLIGHT_ID');
  const free = map.json('data.seats').filter((s) => s.status === 'AVAILABLE').map((s) => s.id);
  if (free.length < TOTAL_P1) throw new Error('not enough free seats on the race flight; run ./lt.sh reset');
  const t1 = Date.now() + 5000;
  const lastRound = t1 + (TOTAL_P1 - 1) * GAP_MS;
  const t2 = lastRound + (HOLD_TTL + 3) * 1000;
  markStart();
  return {
    tokens, flightId: RACE_FLIGHT_ID,
    seats: free.slice(0, TOTAL_P1), // with HOLD_TTL the last seat is the expiry seat
    t1, t2, t3: t2 + 4000, t4: t2 + 9000,
  };
}

function classify(res, phase) {
  let kind = 'unexpected';
  if (res.status === 200) kind = 'winner';
  else if (res.status === 409 && ['SEAT_HELD', 'SEAT_NOT_AVAILABLE'].includes(errorCode(res))) kind = 'loser';
  outcome.add(1, { phase, outcome: kind });
  if (kind === 'unexpected') console.error(`${phase} unexpected status=${res.status} body=${String(res.body).slice(0, 200)}`);
  return kind;
}

export default function (d) {
  const token = d.tokens[__VU - 1];
  // zero-value samples make every threshold sub-metric exist even if no VU takes that branch
  phases.forEach((p) => ['winner', 'loser', 'unexpected', 'booked'].forEach((o) => outcome.add(0, { phase: p, outcome: o })));

  let expiryWinner = false;
  d.seats.forEach((seatId, k) => {
    waitUntil(d.t1 + k * GAP_MS);
    const res = holdSeats(token, [seatId], { phase: 'p1' });
    const kind = classify(res, 'p1');
    if (kind === 'winner' && HOLD_TTL && k === d.seats.length - 1) {
      // the TTL override must actually bind, otherwise p2 can never succeed
      check(res, { 'hold ttl honours LT_HOLD_TTL': (r) => r.json('data.ttlSeconds') <= HOLD_TTL });
    }
  });
  if (!HOLD_TTL) return;

  const seatId = d.seats[d.seats.length - 1];
  waitUntil(d.t2);
  const r2 = classify(holdSeats(token, [seatId], { phase: 'p2' }), 'p2');

  waitUntil(d.t3);
  if (r2 === 'winner') {
    const b = createBooking(token, d.flightId, seatId);
    const ok = b.status === 201;
    outcome.add(ok ? 1 : 0, { phase: 'p3', outcome: 'booked' });
    check(b, { 'winner booking 201': () => ok });
    expiryWinner = ok;
  } else {
    classify(holdSeats(token, [seatId], { phase: 'p3' }), 'p3');
  }

  waitUntil(d.t4);
  classify(holdSeats(token, [seatId], { phase: 'p4' }), 'p4');
  return expiryWinner;
}

export function teardown(d) {
  markEnd();
  // Independent observer: the seat map is read-only and not part of the race.
  const seats = seatMap(d.flightId, d.tokens[0]).json('data.seats');
  const byId = new Map(seats.map((s) => [s.id, s.status]));
  d.seats.forEach((id, k) => {
    const expiry = HOLD_TTL && k === d.seats.length - 1;
    const want = expiry ? 'BOOKED' : (HOLD_TTL ? null : 'HELD');
    if (want === null) return; // short-TTL holds have legitimately expired by now
    console.log(`final seat ${id} status=${byId.get(id)} (expected ${want})`);
    check(null, { [`seat ${id} ends ${want}`]: () => byId.get(id) === want });
  });
}

export function handleSummary(data) {
  return report(data);
}
