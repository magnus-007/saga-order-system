// k6 load test for POST /api/v1/orders (spec sections 12 and 13, M5). Run with load-tests/run.sh.
//
// Places orders at a rising arrival rate from two customers, each request with its own
// Idempotency-Key, and records HTTP throughput and latency. Saga throughput (orders that reach
// CONFIRMED or CANCELLED per second) is read from Prometheus by run.sh afterwards: placing an
// order only starts its saga, so the two numbers differ.
//
// Inside the Compose network: https://order-service:8080 and https://keycloak:8443, trusting the
// dev CA (SSL_CERT_FILE). Passwords arrive as environment variables, never as arguments.
import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';
import exec from 'k6/execution';

const API = __ENV.API || 'https://order-service:8080';
const KEYCLOAK = __ENV.KEYCLOAK || 'https://keycloak:8443';
const INVENTORY = __ENV.INVENTORY || 'https://inventory-service:8080';
const PEAK = Number(__ENV.PEAK_RATE || 30);   // orders per second at the top of the ramp
const MIN = Number(__ENV.STAGE_MINUTES || 1);  // length of the shortest stage; the ramp is 7 of them

const accepted = new Counter('orders_accepted');
const rejected = new Counter('orders_rejected');

export const options = {
  scenarios: {
    orders: {
      executor: 'ramping-arrival-rate',
      startRate: Math.max(1, Math.round(PEAK / 6)),
      timeUnit: '1s',
      preAllocatedVUs: 50,
      maxVUs: 200,
      stages: [
        { target: Math.round(PEAK / 3), duration: `${MIN * 60}s` },
        { target: Math.round((2 * PEAK) / 3), duration: `${MIN * 120}s` },
        { target: PEAK, duration: `${MIN * 120}s` },
        { target: PEAK, duration: `${MIN * 120}s` },
      ],
    },
  },
  // Measured, not targeted (spec section 12); only errors fail the run.
  thresholds: {
    http_req_failed: ['rate<0.01'],
    // Sub-metrics per status code, so the summary can say why requests were rejected.
    ...Object.fromEntries(['0', '400', '401', '403', '429', '500', '502', '503'].map((s) => [`orders_rejected{status:${s}}`, ['count>=0']])),
  },
  summaryTrendStats: ['avg', 'p(50)', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

function token(user, password, scope) {
  const res = http.post(`${KEYCLOAK}/realms/saga/protocol/openid-connect/token`, {
    grant_type: 'password', client_id: 'demo-cli', username: user, password, ...(scope ? { scope } : {}),
  }, { tags: { name: 'keycloak token' } });
  if (res.status !== 200) {
    throw new Error(`token for ${user}: HTTP ${res.status}`);
  }
  return res.json('access_token');
}

// setup() runs once and hands its result to every iteration. Init code runs once per VU, so a
// run id computed there would differ between VUs and name SKUs that were never created.
export function setup() {
  const run = `${Date.now()}`.slice(-6);
  const skus = Array.from({ length: 8 }, (_, i) => `LOAD-${run}-${i}`);
  const admin = token('admin1', __ENV.KC_ADMIN1_PASSWORD);
  const auth = { headers: { Authorization: `Bearer ${admin}`, 'Content-Type': 'application/json' }, tags: { name: 'setup' } };
  skus.forEach((sku, i) => {
    check(http.put(`${API}/admin/v1/catalog/${sku}`, JSON.stringify({ unitPriceMinor: 500 + 250 * i, currency: 'INR', active: true }), auth),
      { 'catalog set': (r) => r.status === 200 });
    check(http.put(`${INVENTORY}/admin/v1/stock/${sku}`, JSON.stringify({ onHand: 1000000 }), auth),
      { 'stock set': (r) => r.status === 200 });
  });
  return { skus };
}

// Access tokens live 5 minutes; each VU keeps one per customer and renews it at 4.
const cached = {};
function customerToken(n) {
  const now = Date.now();
  if (!cached[n] || now - cached[n].at > 240000) {
    cached[n] = { value: token(`customer${n}`, __ENV[`KC_CUSTOMER${n}_PASSWORD`], 'orders:write'), at: now };
  }
  return cached[n].value;
}

export default function (data) {
  const skus = data.skus;
  const n = 1 + (exec.scenario.iterationInTest % 2);
  const lines = 1 + Math.floor(Math.random() * 2);
  const items = [];
  for (let i = 0; i < lines; i++) {
    items.push({ sku: skus[(exec.scenario.iterationInTest + i) % skus.length], quantity: 1 + Math.floor(Math.random() * 3) });
  }
  const res = http.post(`${API}/api/v1/orders`,
    JSON.stringify({ currency: 'INR', paymentToken: Math.random() < 0.05 ? 'tok_decline' : 'tok_ok', items }),
    {
      headers: {
        Authorization: `Bearer ${customerToken(n)}`,
        'Content-Type': 'application/json',
        'Idempotency-Key': crypto.randomUUID(),
      },
      tags: { name: 'POST /api/v1/orders' },
    });
  if (check(res, { 'accepted (202)': (r) => r.status === 202 })) {
    accepted.add(1);
  } else {
    rejected.add(1, { status: String(res.status) });
  }
}

export function handleSummary(data) {
  const post = data.metrics['http_req_duration{name:POST /api/v1/orders}'] || data.metrics.http_req_duration;
  const byStatus = Object.keys(data.metrics).filter((k) => k.startsWith('orders_rejected{status:'))
    .map((k) => `${k.slice('orders_rejected{status:'.length, -1)}: ${data.metrics[k].values.count}`).join(', ');
  return {
    '/results/summary.json': JSON.stringify(data, null, 2),
    stdout: `\nPOST /api/v1/orders: ${data.metrics.orders_accepted ? data.metrics.orders_accepted.values.count : 0} accepted, `
      + `${data.metrics.orders_rejected ? data.metrics.orders_rejected.values.count : 0} rejected${byStatus ? ` (${byStatus})` : ''}; `
      + `p50 ${post.values['p(50)'].toFixed(1)} ms, p95 ${post.values['p(95)'].toFixed(1)} ms, p99 ${post.values['p(99)'].toFixed(1)} ms\n`,
  };
}
