// Realistic mix: ~90% browsing (search / flight detail / seat map), ~10% booking funnel, arriving at an
// open-model rate that steps upward so the point where the system stops keeping up is visible.
// Run: ./lt.sh reset && ./lt.sh run mixed.js RATES=25,50,100,200,400 STEP_SECONDS=45
import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';
import exec from 'k6/execution';
import { BASE, summaryStats, loginMany, funnelIteration, seatMap, report, markStart, markEnd, params, randomInt, FLIGHTS, USERS } from './lib.js';

const rates = (__ENV.RATES || '25,50,100,200,400').split(',').map((x) => parseInt(x, 10));
const step = parseInt(__ENV.STEP_SECONDS || '45', 10);
const maxVus = parseInt(__ENV.MAX_VUS || String(Math.min(USERS, 800)), 10);
const counters = { contention: new Counter('lt_contention'), booked: new Counter('lt_booked') };
const ORIGINS = [['SGN', 'HAN'], ['HAN', 'DAD'], ['DAD', 'SGN']];

export const options = {
  summaryTrendStats: summaryStats,
  setupTimeout: '900s',
  scenarios: {
    mixed: {
      executor: 'ramping-arrival-rate',
      startRate: rates[0],
      timeUnit: '1s',
      preAllocatedVUs: Math.min(100, maxVus),
      maxVUs: maxVus,
      stages: rates.flatMap((r) => [{ duration: '10s', target: r }, { duration: `${step}s`, target: r }]),
    },
  },
  thresholds: {
    // one sub-metric per plateau so the summary shows latency and achieved rate at every load level
    ...Object.fromEntries(rates.flatMap((r) => [
      [`http_req_duration{stage:${r}}`, ['max>=0']],
      [`iterations{stage:${r}}`, ['count>=0']],
      [`http_req_failed{stage:${r}}`, ['rate<0.01']],
    ])),
    http_req_failed: ['rate<0.01'],
    'http_req_duration{name:search}': ['p(95)<800'],
    'http_req_duration{name:seat-map}': ['p(95)<800'],
    dropped_iterations: ['count==0'],
  },
};

export function setup() {
  const tokens = loginMany(maxVus);
  markStart();
  return { tokens, startedAt: Date.now() };
}

export function teardown() {
  markEnd();
}

// Every request carries the target rate of the plateau it was sent in ('ramp' while stepping up).
function stageLabel(d) {
  const block = (10 + step) * 1000;
  const elapsed = Date.now() - d.startedAt;
  const idx = Math.min(rates.length - 1, Math.max(0, Math.floor(elapsed / block)));
  return elapsed % block < 10000 ? 'ramp' : String(rates[idx]);
}

export default function (d) {
  exec.vu.metrics.tags.stage = stageLabel(d);
  const token = d.tokens[(__VU - 1) % d.tokens.length];
  const roll = Math.random();
  if (roll < 0.45) {
    const [o, t] = ORIGINS[Math.floor(Math.random() * ORIGINS.length)];
    const r = http.get(`${BASE}/flights/search?origin=${o}&destination=${t}&size=20`, params(null, 'search'));
    check(r, { 'search 200': (x) => x.status === 200 });
  } else if (roll < 0.65) {
    const r = http.get(`${BASE}/flights/${randomInt(FLIGHTS)}`, params(null, 'flight-detail'));
    check(r, { 'detail 200': (x) => x.status === 200 });
  } else if (roll < 0.9) {
    const r = seatMap(randomInt(FLIGHTS), null);
    check(r, { 'seat map 200': (x) => x.status === 200 });
  } else {
    funnelIteration(token, 0.7, counters);
  }
}

export function handleSummary(data) {
  return report(data, ['dropped_iterations', 'checks']);
}
