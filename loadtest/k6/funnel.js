// Booking funnel: browse -> seat map -> hold -> create booking -> cancel, ramping virtual users to find the knee
// where latency bends or errors start. Seats are picked at random, so some honest contention (409) is expected.
// Run: ./lt.sh reset && ./lt.sh run funnel.js STAGES=20,50,100,200 STAGE_SECONDS=60
import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter } from 'k6/metrics';
import { BASE, summaryStats, loginMany, funnelIteration, report, markStart, markEnd, USERS, params } from './lib.js';

const stages = (__ENV.STAGES || '20,50,100,200').split(',').map((x) => parseInt(x, 10));
const secs = parseInt(__ENV.STAGE_SECONDS || '60', 10);
const maxVus = Math.max(...stages);
if (maxVus > USERS) throw new Error(`STAGES peak ${maxVus} exceeds seeded USERS=${USERS}`);

const counters = { contention: new Counter('lt_contention'), booked: new Counter('lt_booked') };
const outcomes = new Counter('lt_funnel_outcome');

export const options = {
  summaryTrendStats: summaryStats,
  setupTimeout: '900s',
  scenarios: {
    funnel: {
      executor: 'ramping-vus',
      startVUs: 1,
      stages: stages.flatMap((t) => [{ duration: '10s', target: t }, { duration: `${secs}s`, target: t }]),
      gracefulRampDown: '30s',
    },
  },
  thresholds: {
    http_req_failed: ['rate<0.01'],
    'http_req_duration{name:hold-seats}': ['p(95)<1000'],
    'http_req_duration{name:create-booking}': ['p(95)<2000'],
    checks: ['rate>0.99'],
  },
};

export function setup() {
  const tokens = loginMany(maxVus);
  markStart();
  return { tokens };
}

export function teardown() {
  markEnd();
}

export default function (d) {
  const label = funnelIteration(d.tokens[__VU - 1], 0.7, counters);
  outcomes.add(1, { outcome: label });
  sleep(0.5 + Math.random());
}

export function handleSummary(data) {
  return report(data, ['checks']);
}
