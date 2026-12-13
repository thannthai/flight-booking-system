// With the limiter ON (LT_RATE_LIMIT=true) abusive login traffic must be refused with 429, never 5xx.
// Run: ./lt.sh restart-backend LT_RATE_LIMIT=true && ./lt.sh run rate-limit.js
import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';
import { BASE, summaryStats, params, report } from './lib.js';

const outcome = new Counter('lt_ratelimit');
http.setResponseCallback(http.expectedStatuses(200, 401, 429));

export const options = {
  summaryTrendStats: summaryStats,
  scenarios: { abuse: { executor: 'per-vu-iterations', vus: 5, iterations: 20, maxDuration: '2m' } },
  thresholds: {
    'lt_ratelimit{status:429}': ['count>0'],
    'lt_ratelimit{status:500}': ['count==0'],
    'lt_ratelimit{status:502}': ['count==0'],
    'lt_ratelimit{status:503}': ['count==0'],
  },
};

export default function () {
  // Wrong password on purpose: exercises the per-address rule and the failed-login limiter.
  const r = http.post(`${BASE}/auth/login`, JSON.stringify({ email: 'nobody@loadtest.local', password: 'wrong-password-1' }),
    params(null, 'login'));
  outcome.add(1, { status: String(r.status) });
  ['500', '502', '503'].forEach((s) => outcome.add(0, { status: s }));
  check(r, { 'never 5xx': (x) => x.status < 500 });
}

export function handleSummary(data) {
  return report(data);
}
