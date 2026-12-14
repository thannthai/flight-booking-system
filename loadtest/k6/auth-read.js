// Authenticated read load: GET /bookings/my at stepped arrival rates, modelled on the checkout page polling its
// booking/payment status every few seconds. Unlike mixed.js (~90 % public endpoints that never reach the user
// lookup), every request here runs the JWT filter, the Redis blacklist check and the user lookup.
// Run: ./lt.sh run auth-read.js RATES=300,600,1000,1500 STEP_SECONDS=40
import http from 'k6/http';
import { check } from 'k6';
import exec from 'k6/execution';
import { BASE, summaryStats, loginMany, params, report, markStart, markEnd, USERS } from './lib.js';

const rates = (__ENV.RATES || '300,600,1000,1500').split(',').map((x) => parseInt(x, 10));
const step = parseInt(__ENV.STEP_SECONDS || '40', 10);
const maxVus = Math.min(USERS, parseInt(__ENV.MAX_VUS || '1000', 10));

export const options = {
  summaryTrendStats: summaryStats,
  setupTimeout: '900s',
  scenarios: {
    polling: {
      executor: 'ramping-arrival-rate', startRate: rates[0], timeUnit: '1s',
      preAllocatedVUs: Math.min(100, maxVus), maxVUs: maxVus,
      stages: rates.flatMap((r) => [{ duration: '10s', target: r }, { duration: `${step}s`, target: r }]),
    },
  },
  thresholds: {
    ...Object.fromEntries(rates.flatMap((r) => [
      [`http_req_duration{stage:${r}}`, ['max>=0']],
      [`iterations{stage:${r}}`, ['count>=0']],
      [`http_req_failed{stage:${r}}`, ['rate<0.01']],
    ])),
    http_req_failed: ['rate<0.01'],
    dropped_iterations: ['count>=0'],
  },
};

export function setup() {
  const tokens = loginMany(maxVus);
  markStart();
  return { tokens, startedAt: Date.now() };
}

function stageLabel(d) {
  const block = (10 + step) * 1000;
  const elapsed = Date.now() - d.startedAt;
  const idx = Math.min(rates.length - 1, Math.max(0, Math.floor(elapsed / block)));
  return elapsed % block < 10000 ? 'ramp' : String(rates[idx]);
}

export default function (d) {
  exec.vu.metrics.tags.stage = stageLabel(d);
  const res = http.get(`${BASE}/bookings/my`, params(d.tokens[(__VU - 1) % d.tokens.length], 'my-bookings'));
  check(res, { 'my bookings 200': (r) => r.status === 200 });
}

export function teardown() { markEnd(); }
export function handleSummary(data) { return report(data, ['dropped_iterations', 'checks']); }
