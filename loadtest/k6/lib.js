// Shared helpers for the k6 scenarios. Everything talks to the public HTTP API only.
import http from 'k6/http';
import { check, sleep } from 'k6';

export const BASE = __ENV.BASE_URL || 'http://backend:8080/api/v1';
const PASSWORD = __ENV.LT_PASSWORD;
export const USERS = parseInt(__ENV.USERS || '1000', 10);
export const FLIGHTS = parseInt(__ENV.FLIGHTS || '200', 10);

// 200 and 409 are the only outcomes a well-behaved contended endpoint may return; anything else is a defect.
http.setResponseCallback(http.expectedStatuses(200, 201, 409));

export const summaryStats = ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'];

export function email(i) {
  return `lt_user_${i}@loadtest.local`;
}

export function login(i) {
  const res = http.post(`${BASE}/auth/login`,
    JSON.stringify({ email: email(i), password: PASSWORD }),
    { headers: { 'Content-Type': 'application/json' }, tags: { name: 'login' }, timeout: '120s' });
  if (res.status !== 200) {
    throw new Error(`login failed for user ${i}: ${res.status} ${res.body}`);
  }
  return res.json('data.accessToken');
}

// Logs users 1..n in with bounded parallelism (BCrypt is CPU heavy; this is setup, not the measured phase).
export function loginMany(n, batch = 20) {
  const tokens = [];
  for (let start = 1; start <= n; start += batch) {
    const reqs = [];
    for (let i = start; i < Math.min(start + batch, n + 1); i++) {
      reqs.push(['POST', `${BASE}/auth/login`,
        JSON.stringify({ email: email(i), password: PASSWORD }),
        { headers: { 'Content-Type': 'application/json' }, tags: { name: 'login' }, timeout: '120s' }]);
    }
    const res = http.batch(reqs);
    res.forEach((r, k) => {
      if (r.status !== 200) throw new Error(`login failed for user ${start + k}: ${r.status} ${r.body}`);
      tokens.push(r.json('data.accessToken'));
    });
  }
  return tokens;
}

export function params(token, name, extra = {}) {
  const headers = { 'Content-Type': 'application/json' };
  if (token) headers.Authorization = `Bearer ${token}`;
  return { headers, tags: { name, ...extra }, timeout: '90s' };
}

export function seatMap(flightId, token) {
  return http.get(`${BASE}/flights/${flightId}/seats`, params(token, 'seat-map'));
}

export function holdSeats(token, seatIds, extraTags = {}) {
  return http.post(`${BASE}/bookings/hold-seats`, JSON.stringify({ seatIds }), params(token, 'hold-seats', extraTags));
}

export function errorCode(res) {
  try { return res.json('errorCode'); } catch (e) { return null; }
}

// One adult, one seat. identity number is unique per (VU, iteration) so active-ticket duplicate rules never fire.
export function bookingBody(flightId, seatId) {
  const doc = String(100000000000 + __VU * 100000 + __ITER);
  return JSON.stringify({
    tripType: 'ONE_WAY',
    flightIds: [flightId],
    contactInfo: { fullName: 'Load Test', email: 'lt@loadtest.local', phone: '0900000000' },
    passengers: [{
      fullName: 'Load Test Passenger', dateOfBirth: '1990-01-01', gender: 'MALE', nationality: 'VNM',
      passengerType: 'ADULT', identityType: 'CITIZEN_ID', identityNumber: doc, identityExpiry: '2040-01-01',
    }],
    seatSelections: [{ flightSeatId: seatId, flightId, passengerIndex: 0 }],
  });
}

export function createBooking(token, flightId, seatId) {
  return http.post(`${BASE}/bookings`, bookingBody(flightId, seatId), params(token, 'create-booking'));
}

export function cancelBooking(token, bookingId) {
  return http.post(`${BASE}/bookings/${bookingId}/cancel`, null, params(token, 'cancel-booking'));
}

export function randomInt(max) {
  return 1 + Math.floor(Math.random() * max);
}

// Browse -> pick a random free seat -> hold -> book -> (usually) cancel. Returns an outcome label.
export function funnelIteration(token, cancelRatio, counters) {
  const flightId = randomInt(FLIGHTS);
  const seats = seatMap(flightId, token);
  if (!check(seats, { 'seat map 200': (r) => r.status === 200 })) return 'seat-map-failed';
  const free = seats.json('data.seats').filter((s) => s.status === 'AVAILABLE');
  if (free.length === 0) return 'flight-full';
  const seat = free[Math.floor(Math.random() * free.length)];

  const hold = holdSeats(token, [seat.id]);
  if (hold.status === 409) { counters.contention.add(1); return 'hold-contended'; }
  if (!check(hold, { 'hold 200': (r) => r.status === 200 })) return 'hold-failed';

  sleep(0.1 + Math.random() * 0.4); // customer typing passenger details

  const booking = createBooking(token, flightId, seat.id);
  if (booking.status === 409) { counters.contention.add(1); return 'book-contended'; }
  if (!check(booking, { 'booking 201': (r) => r.status === 201 })) return 'book-failed';
  counters.booked.add(1);

  if (Math.random() < cancelRatio) {
    const c = cancelBooking(token, booking.json('data.id'));
    check(c, { 'cancel 200': (r) => r.status === 200 });
  }
  return 'booked';
}

// lt.sh reads these markers from the k6 log to query Prometheus for exactly the measured window
// (setup logins and teardown are excluded).
export function markStart() { console.log(`LT_WINDOW_START=${Date.now()}`); }
export function markEnd() { console.log(`LT_WINDOW_END=${Date.now()}`); }

export function waitUntil(epochMs) {
  const ms = epochMs - Date.now();
  if (ms > 0) sleep(ms / 1000);
}

// Compact text report + the full summary as JSON in /results (the host's loadtest/results/).
export function report(data, extraMetrics = []) {
  const name = __ENV.RUN_NAME || 'run';
  const lines = [`\n=== ${name} ===`];
  const want = ['http_reqs', 'http_req_failed', 'iterations', ...extraMetrics];
  Object.keys(data.metrics).forEach((m) => {
    const v = data.metrics[m].values;
    if (m.startsWith('http_req_duration')) {
      lines.push(`${m}: med=${fmt(v.med)} p90=${fmt(v['p(90)'])} p95=${fmt(v['p(95)'])} p99=${fmt(v['p(99)'])} max=${fmt(v.max)} ms (n=${v.count ?? '-'})`);
    } else if (m.startsWith('http_reqs{') && v.count > 0) {
      lines.push(`${m}: ${v.count}`);
    } else if (m.startsWith('iterations{stage:')) {
      const secs = parseInt(__ENV.STEP_SECONDS || '45', 10);
      lines.push(`${m}: ${v.count} iterations = ${(v.count / secs).toFixed(0)}/s achieved over a ${secs}s plateau`);
    } else if (m.startsWith('http_req_failed{stage:')) {
      lines.push(`${m}: error rate ${(v.rate * 100).toFixed(2)}%`);
    } else if (want.includes(m) || m.startsWith('lt_') || m.startsWith('race_')) {
      lines.push(`${m}: ${JSON.stringify(v)}`);
    }
  });
  Object.keys(data.metrics).forEach((m) => {
    const t = data.metrics[m].thresholds;
    if (t) Object.keys(t).forEach((k) => lines.push(`THRESHOLD ${m} ${k}: ${t[k].ok ? 'PASS' : 'FAIL'}`));
  });
  return { stdout: lines.join('\n') + '\n', [`/results/${name}.json`]: JSON.stringify(data, null, 2) };
}

function fmt(x) {
  return x === undefined ? '-' : x.toFixed(1);
}
