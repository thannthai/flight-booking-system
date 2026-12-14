// Public read path only (no login, no Redis, no user lookup): seat map 45 %, search 40 %, flight detail 15 %, at
// stepped arrival rates. Isolates the cost of the read endpoints from the booking funnel in mixed.js.
// Run: ./lt.sh run reads.js RATES=1500,2500,3500,4500 STEP_SECONDS=30
import http from 'k6/http';
import { check } from 'k6';
import exec from 'k6/execution';
import { BASE, summaryStats, params, report, markStart, markEnd, randomInt, FLIGHTS } from './lib.js';

const rates = (__ENV.RATES || '1500,2500,3500,4500').split(',').map((x) => parseInt(x, 10));
const step = parseInt(__ENV.STEP_SECONDS || '30', 10);
const ROUTES = [['SGN', 'HAN'], ['HAN', 'DAD'], ['DAD', 'SGN']];

export const options = {
  summaryTrendStats: summaryStats,
  scenarios: {
    reads: {
      executor: 'ramping-arrival-rate', startRate: rates[0], timeUnit: '1s',
      preAllocatedVUs: 200, maxVUs: 1500,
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

export function setup() { markStart(); return { startedAt: Date.now() }; }

function stageLabel(d) {
  const block = (10 + step) * 1000;
  const elapsed = Date.now() - d.startedAt;
  const idx = Math.min(rates.length - 1, Math.max(0, Math.floor(elapsed / block)));
  return elapsed % block < 10000 ? 'ramp' : String(rates[idx]);
}

export default function (d) {
  exec.vu.metrics.tags.stage = stageLabel(d);
  const roll = Math.random();
  let res;
  if (roll < 0.45) res = http.get(`${BASE}/flights/${randomInt(FLIGHTS)}/seats`, params(null, 'seat-map'));
  else if (roll < 0.85) {
    const [o, t] = ROUTES[Math.floor(Math.random() * ROUTES.length)];
    res = http.get(`${BASE}/flights/search?origin=${o}&destination=${t}&size=20`, params(null, 'search'));
  } else res = http.get(`${BASE}/flights/${randomInt(FLIGHTS)}`, params(null, 'flight-detail'));
  check(res, { 'read 200': (r) => r.status === 200 });
}

export function teardown() { markEnd(); }
export function handleSummary(data) { return report(data, ['dropped_iterations', 'checks']); }
