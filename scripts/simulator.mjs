// Tomato Live simulator: creates actors, 100 moving riders and 200 orders, then reports.
// Usage: node simulator.mjs https://your-app.onrender.com
// Optional env: ORDERS=200 RIDERS=100 SPREAD=120 WAIT=240 WEBHOOK_SECRET=whsec_aiopen_r2_test
import crypto from 'node:crypto';

const BASE = (process.argv[2] || process.env.BASE_URL || 'http://localhost:8080').replace(/\/$/, '');
const N_ORDERS = +(process.env.ORDERS || 200);
const N_RIDERS = +(process.env.RIDERS || 100);
const SPREAD = +(process.env.SPREAD || 120); // seconds over which orders are created
const WAIT = +(process.env.WAIT || 240); // extra seconds to wait for deliveries
const SECRET = process.env.WEBHOOK_SECRET || 'whsec_aiopen_r2_test';
const NEAR = { lat: 28.6139, lng: 77.209 };

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const rnd = (a, b) => a + Math.random() * (b - a);
const pick = (arr) => arr[Math.floor(Math.random() * arr.length)];

async function api(method, path, token, body, headers = {}) {
  const res = await fetch(BASE + path, {
    method,
    headers: {
      'Content-Type': 'application/json',
      ...(token ? { Authorization: 'Bearer ' + token } : {}),
      ...headers,
    },
    body: body === undefined ? undefined : typeof body === 'string' ? body : JSON.stringify(body),
  });
  const text = await res.text();
  let json = null;
  try { json = JSON.parse(text); } catch { /* not json */ }
  return { status: res.status, json, text };
}

const stats = { created: 0, orderFail: 0, paid: 0, accepted: 0, acceptRejected: 0, delivered: 0, pings: 0, errors: 0, staleOffers: 0 };
const transitionFailures = {}; // "<STATUS>:<HTTP_STATUS>" -> count
const assigned = {}; // orderId -> Set of riderIds whose accept succeeded
const runOrderIds = new Set();
const inFlightOffers = new Set();
let done = false;

function recordTransitionFailure(targetStatus, httpStatus) {
  const key = `${targetStatus}:${httpStatus}`;
  transitionFailures[key] = (transitionFailures[key] || 0) + 1;
}
let actors;

async function riderLoop(r) {
  let lat = NEAR.lat + rnd(-0.01, 0.01);
  let lng = NEAR.lng + rnd(-0.01, 0.01);
  let lastPing = 0;
  const seen = new Set();
  while (!done) {
    try {
      if (Date.now() - lastPing >= 5000) {
        lat += rnd(-0.0005, 0.0005);
        lng += rnd(-0.0005, 0.0005);
        await api('POST', `/api/riders/${r.id}/location`, r.token, { lat, lng });
        stats.pings++;
        lastPing = Date.now();
      }
      const o = await api('GET', `/api/riders/${r.id}/offers`, r.token);
      for (const off of o.json?.offers || []) {
        if (done) break;
        if (seen.has(off.offer_id)) continue;
        seen.add(off.offer_id);
        if (!runOrderIds.has(off.order_id)) {
          stats.staleOffers++;
          continue;
        }
        const p = handleOffer(r, off)
          .catch(() => stats.errors++)
          .finally(() => inFlightOffers.delete(p));
        inFlightOffers.add(p);
      }
    } catch { stats.errors++; }
    await sleep(1500);
  }
}

async function handleOffer(r, off) {
  const a = await api('POST', `/api/riders/${r.id}/offers/${off.offer_id}/accept`, r.token);
  if (a.status >= 300) { stats.acceptRejected++; return; }
  stats.accepted++;
  (assigned[off.order_id] ||= new Set()).add(r.id);
  await sleep(rnd(2000, 5000));
  const p = await api('POST', `/api/orders/${off.order_id}/status`, r.token, { status: 'PICKED_UP' });
  if (p.status >= 300) { recordTransitionFailure('PICKED_UP', p.status); return; }
  await sleep(rnd(2000, 5000));
  const d = await api('POST', `/api/orders/${off.order_id}/status`, r.token, { status: 'DELIVERED' });
  if (d.status >= 300) { recordTransitionFailure('DELIVERED', d.status); return; }
  stats.delivered++;
}

async function orderFlow(i) {
  const c = pick(actors.customers);
  const rest = pick(actors.restaurants);
  const body = {
    restaurant_id: rest.id,
    items: [{ name: 'Biryani', qty: 1 + (i % 3), price: 150.5 }],
    dropoff: { lat: NEAR.lat + rnd(-0.01, 0.01), lng: NEAR.lng + rnd(-0.01, 0.01) },
  };
  const r = await api('POST', '/api/orders', c.token, body, { 'Idempotency-Key': crypto.randomUUID() });
  if (r.status >= 300) { stats.orderFail++; return; }
  stats.created++;
  const id = r.json.id;
  runOrderIds.add(id);
  const evt = JSON.stringify({
    id: 'evt_' + crypto.randomUUID(),
    type: 'payment.succeeded',
    data: { order_id: id, amount: r.json.total },
  });
  const t = Math.floor(Date.now() / 1000);
  const sig = crypto.createHmac('sha256', SECRET).update(`${t}.${evt}`).digest('hex');
  const w = await api('POST', '/api/payments/webhook', null, evt, { 'X-Signature': `t=${t},v1=${sig}` });
  if (w.status >= 300) { stats.orderFail++; return; }
  stats.paid++;
  const acc = await api('POST', `/api/orders/${id}/status`, rest.token, { status: 'ACCEPTED' });
  if (acc.status >= 300) { recordTransitionFailure('ACCEPTED', acc.status); return; }
  await sleep(rnd(1000, 3000));
  const rdy = await api('POST', `/api/orders/${id}/status`, rest.token, { status: 'READY' });
  if (rdy.status >= 300) recordTransitionFailure('READY', rdy.status);
}

async function main() {
  console.log(`Target ${BASE}: ${N_ORDERS} orders, ${N_RIDERS} riders`);
  const a = await api('POST', '/api/eval/actors', null, {
    riders: N_RIDERS, restaurants: 5, customers: 20, near: NEAR, rider_capacity: 2,
  });
  if (a.status >= 300) { console.error('eval/actors failed', a.status, a.text); process.exit(1); }
  actors = a.json;
  const riderLoops = actors.riders.map((r) => riderLoop(r));
  await sleep(2000);

  const flows = [];
  for (let i = 0; i < N_ORDERS; i++) {
    flows.push(orderFlow(i).catch(() => stats.errors++));
    await sleep((SPREAD * 1000) / N_ORDERS);
  }
  await Promise.all(flows);
  console.log('All orders sent, waiting for deliveries...', stats);

  const deadline = Date.now() + WAIT * 1000;
  while (Date.now() < deadline && stats.delivered < stats.created) {
    await sleep(3000);
    console.log(`delivered ${stats.delivered}/${stats.created}`);
  }
  done = true;
  await Promise.allSettled(riderLoops);
  await Promise.allSettled([...inFlightOffers]);

  const doubles = Object.entries(assigned).filter(([, s]) => s.size > 1);
  const unassigned = Math.max(0, runOrderIds.size - Object.keys(assigned).length);
  console.log('\n=== REPORT ===');
  console.log(stats);
  console.log('Failed transitions:', transitionFailures);
  console.log('Stale offers skipped:', stats.staleOffers);
  console.log('Orders with MORE THAN ONE rider accepted:', doubles.length);
  console.log('Orders never assigned:', unassigned);
  process.exit(doubles.length ? 2 : 0);
}

main();
