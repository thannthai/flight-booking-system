// Redis outage drill. Steady hold traffic on private seats (no contention) while the shell script stops Redis
// at +PHASE s and restarts it at +2*PHASE s. Requests are tagged before/down/after/recovered by elapsed time so
// the summary shows what a customer experiences during the outage and how fast service returns.
// A constant-rate read probe (seat map + search, which never touch Redis) runs alongside: holdSeats keeps a
// database connection while it waits for Redis, so a Redis outage can starve readers of connections too.
// PHASE should exceed Lettuce's 60 s default command timeout (default 75) or the timeout path is never reached.
// Run via ./scripts/redis-chaos.sh (it starts Redis control and this script together).
import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter } from 'k6/metrics';
import { BASE, summaryStats, loginMany, holdSeats, seatMap, errorCode, report, markStart, markEnd } from './lib.js';

const VUS = parseInt(__ENV.VUS || '20', 10);
const PHASE = parseInt(__ENV.PHASE || '75', 10);
const statuses = new Counter('lt_status');

// one sub-metric per (kind, phase, status) so the summary counts what customers actually received
const phaseNames = ['before', 'down', 'after', 'recovered'];
const statusCounts = {};
['hold', 'read'].forEach((k) => phaseNames.forEach((ph) => ['200', '401', '404', '409', '500', '502', '503', '0'].forEach((st) => {
  statusCounts[`http_reqs{kind:${k},phase:${ph},status:${st}}`] = ['count>=0'];
})));

// Expectations once Redis failures are answered as 503: no request may be reported as an invalid token (401) and
// none may hang for the old 60 s command timeout while Redis is down.
statusCounts['http_reqs{kind:hold,phase:down,status:401}'] = ['count==0'];
statusCounts['http_reqs{kind:hold,phase:down,status:500}'] = ['count==0'];
statusCounts['http_req_duration{kind:hold,phase:down}'] = ['p(99)<5000', 'max<15000'];

export const options = {
  summaryTrendStats: summaryStats,
  setupTimeout: '300s',
  scenarios: {
    drill: { executor: 'constant-vus', vus: VUS, duration: `${PHASE * 3 + 20}s`, gracefulStop: '120s', exec: 'holdTraffic' },
    reads: {
      executor: 'constant-arrival-rate', rate: 10, timeUnit: '1s', duration: `${PHASE * 3 + 20}s`,
      preAllocatedVUs: 20, maxVUs: 200, gracefulStop: '120s', exec: 'readProbe',
    },
  },
  thresholds: {
    ...statusCounts,
    'http_req_duration{kind:read,phase:before}': ['max>=0'],
    'http_req_duration{kind:read,phase:down}': ['max>=0'],
    'http_req_duration{kind:read,phase:after}': ['max>=0'],
    'http_req_duration{kind:read,phase:recovered}': ['max>=0'],
    'http_req_failed{kind:read,phase:down}': ['rate>=0'],
    'http_req_duration{phase:before}': ['max>=0'],
    'http_req_duration{phase:down}': ['max>=0'],
    'http_req_duration{phase:after}': ['max>=0'],
    'http_req_duration{phase:recovered}': ['max>=0'],
  },
};

export function setup() {
  const tokens = loginMany(VUS);
  const map = seatMap(1, tokens[0]);
  const seats = map.json('data.seats').filter((s) => s.status === 'AVAILABLE').map((s) => s.id);
  // Each VU owns 5 seats of flight 1 so holds never contend with each other.
  markStart();
  console.log('chaos-ready');
  return { tokens, seats, startedAt: Date.now() };
}

function phaseOf(startedAt) {
  const t = (Date.now() - startedAt) / 1000;
  if (t < PHASE) return 'before';
  if (t < PHASE * 2) return 'down';
  if (t < PHASE * 2 + 15) return 'after';
  return 'recovered';
}

export function holdTraffic(d) {
  const mine = d.seats.slice((__VU - 1) * 5, (__VU - 1) * 5 + 5);
  const seat = mine[__ITER % mine.length];
  const phase = phaseOf(d.startedAt);
  const res = holdSeats(d.tokens[__VU - 1], [seat], { phase, kind: 'hold' });
  statuses.add(1, { phase, status: String(res.status), code: errorCode(res) || 'none', kind: 'hold' });
  sleep(0.2);
}

export function readProbe(d) {
  const phase = phaseOf(d.startedAt);
  const tags = { phase, kind: 'read' };
  const res = (__ITER % 2 === 0)
    ? http.get(`${BASE}/flights/${1 + (__ITER % 50)}/seats`, { tags: { name: 'seat-map', ...tags }, timeout: '90s' })
    : http.get(`${BASE}/flights/search?origin=SGN&destination=HAN&size=20`, { tags: { name: 'search', ...tags }, timeout: '90s' });
  statuses.add(1, { phase, status: String(res.status), code: errorCode(res) || 'none', kind: 'read' });
}

export function teardown() {
  markEnd();
}

export function handleSummary(data) {
  return report(data);
}
