# Tomato Live

Backend service for food-order dispatch and live delivery tracking, built with Java 21, Spring Boot, PostgreSQL (`JdbcClient` + Flyway), Redis (GEO), Spring Security (JWT resource server), and Server-Sent Events (SSE).

Live URL: `https://tomato-live-lj5u.onrender.com/docs`

---

## 1. Architecture

The application is a single deployable organized into nine packages under `com.TomatoLive.Project`:

- `auth` — Stateless JWT validation (`SecurityConfig`, `JwtRolesConverter`) and token minting (`JwtTokenService`).
- `common` — Shared error response (`ApiError`, `ApiException`, `GlobalExceptionHandler`).
- `eval` — Test-actor seeding endpoint (`EvalController`, `EvalService`).
- `order` — Order creation, idempotency, state machine, status history, and order reads (`OrderController`, `OrderService`, `OrderStateMachine`).
- `payment` — Signed payment webhook verification and deduplication (`PaymentWebhookController`, `PaymentService`).
- `rider` — Rider GPS ingestion, nearest-online lookup, and offline sweeper (`RiderLocationController`, `RiderLocationService`).
- `dispatch` — Background dispatch worker and rider offer endpoints (`DispatchWorker`, `OfferService`, `RiderOfferController`).
- `tracking` — SSE emitter registry, post-commit status pushes, scheduled location pushes, and ETA calculation (`TrackingController`, `TrackingRegistry`, `TrackingService`).
- `support` — Tool-augmented AI support and deterministic delay classification (`SupportController`, `AdminDelaysController`, `SupportService`, `SupportTools`, `DelayClassifier`, `GeminiLlmClient`).

### Order Flow (`PLACED` to `DELIVERED`)

1. A customer creates an order via `POST /api/orders` with an `Idempotency-Key` header. The server computes the `total`, stores the order in `PLACED` (`payment_status = PENDING`), and records an initial `order_status_history` row.
2. A payment provider calls `POST /api/payments/webhook`. After HMAC-SHA256 verification and `payment_events` deduplication, `orders.payment_status` becomes `PAID`.
3. The restaurant moves the order `PLACED -> ACCEPTED -> READY` via `POST /api/orders/{id}/status`. Moving to `READY` inserts a `PENDING` row into `dispatch_jobs` in the same database transaction.
4. `DispatchWorker` polls `dispatch_jobs` every second, queries Redis for the nearest online riders, reserves capacity on a rider (`load < capacity`), and creates a `PENDING` offer with a 30-second `expires_at`.
5. The rider accepts via `POST /api/riders/{id}/offers/{offerId}/accept`, which atomically marks the offer `ACCEPTED` and sets `orders.rider_id`.
6. The rider moves the order `READY -> PICKED_UP -> DELIVERED`. On `DELIVERED` (or `CANCELLED`), the rider's reserved `load` is decremented. Connected SSE clients receive `"status"` and `"location"` events until the terminal state closes the stream.

---

## 2. Key Design Decisions

- **Idempotency with `INSERT ... ON CONFLICT DO NOTHING`**: Avoids check-then-insert race conditions. If the insert conflicts on `(customer_id, idempotency_key)`, the service reads the existing row and compares `request_hash` (SHA-256 of `restaurant_id`, `items`, `dropoff`): matching requests return `201` with the original order; differing bodies return `409 IDEMPOTENCY_KEY_REUSED`.
- **Conditional `UPDATE` state machine**: Allowed transitions and roles live in a single map in `OrderStateMachine`. State changes execute `UPDATE orders SET status = :to WHERE id = :id AND status = :from`; `0` updated rows return `409 ILLEGAL_TRANSITION` without read-then-write races.
- **Capacity reserved at offer time**: `riders.load` counts both `PENDING` offers and `ACCEPTED` undelivered orders. The worker reserves capacity with `UPDATE riders SET load = load + 1 WHERE id = :id AND load < capacity` before creating an offer, preventing concurrent jobs from overbooking a rider.
- **`FOR UPDATE SKIP LOCKED` worker**: `DispatchWorker` runs every 1 second and processes up to 20 due jobs, each in its own short `TransactionTemplate` transaction claiming one row with `LIMIT 1 FOR UPDATE SKIP LOCKED`. One failing job is logged and does not roll back or block other jobs.
- **Redis GEO + `lastseen` sorted set for locations**: `POST /api/riders/{id}/location` writes `GEOADD riders:geo` and `ZADD riders:lastseen` in a single pipelined Redis round trip with zero Postgres writes. `findNearestOnline` filters out riders older than `app.rider-offline-seconds`, and a 10-second sweeper removes stale entries from both sets.
- **Webhook HMAC with timestamp tolerance and event-id dedupe**: `POST /api/payments/webhook` reads the raw body string, rejects timestamps older than 300 seconds, verifies `HMAC-SHA256(secret, "<t>.<rawBody>")` with `MessageDigest.isEqual` before parsing JSON, and deduplicates events via `INSERT INTO payment_events ... ON CONFLICT (id) DO NOTHING`.
- **SSE registry and ETA formula**: `TrackingRegistry` keeps open `SseEmitter` instances in a `ConcurrentHashMap<Long, CopyOnWriteArrayList<TrackedEmitter>>` with cached order state, listens to `OrderChangedEvent` at `TransactionPhase.AFTER_COMMIT`, and pushes `"location"` events every 2 seconds from Redis only. ETA uses haversine distance in metres divided by `app.rider-speed-kmh` (default `20`), rounded up to whole seconds, targeting pickup before `PICKED_UP` and dropoff after.
- **AI support with tools + deterministic fallback**: `SupportService` exposes read-only database/Redis tools (`get_order_status`, `get_rider_info`, `get_delay_facts`) to `LlmClient` for up to 4 rounds, always sourcing `status` and `delay_reason` from Postgres/Java (`DelayClassifier`) rather than model output. If the LLM is disabled, unconfigured, errors, or times out (10s), a deterministic template builds the `200` response from tool results.

---

## 3. Concurrency & Scaling Q&A

- **How is double assignment prevented?**
  1. `offers` has a partial unique index `UNIQUE (order_id) WHERE status IN ('PENDING', 'ACCEPTED')`, so Postgres rejects a second live offer for the same order.
  2. `DispatchWorker` claims one job per transaction with `FOR UPDATE SKIP LOCKED`.
  3. `OfferService.acceptOffer` atomically transitions the offer (`WHERE id = :offerId AND rider_id = :riderId AND status = 'PENDING' AND expires_at > now()`) and then sets `orders.rider_id` (`WHERE id = :orderId AND rider_id IS NULL AND status = 'READY'`).
- **What happens when a rider accepts after the timeout?**
  `acceptOffer` checks `expires_at > now()` in the `UPDATE offers` predicate, so `0` rows match and the endpoint returns `409 OFFER_EXPIRED_OR_TAKEN`. On the next worker tick, `DispatchWorker` expires the `PENDING` offer (`UPDATE offers SET status = 'EXPIRED' WHERE id = :id AND status = 'PENDING'`), decrements `riders.load`, and offers the order to the next nearest online rider.
- **How do location writes scale?**
  Location pings never touch Postgres or trigger SSE/ETA work synchronously. Each ping executes a single pipelined Redis command (`GEOADD` + `ZADD`), and the 2-second SSE loop only queries Redis for riders currently attached to open tracking streams.

---

## 4. API Endpoints

| Method | Path | Allowed Roles | Notes |
| --- | --- | --- | --- |
| `POST` | `/api/eval/actors` | Public | Active only when `app.eval-enabled=true` |
| `POST` | `/api/payments/webhook` | Public | Verified via `X-Signature` (`t=<unix>,v1=<hex>`) |
| `POST` | `/api/orders` | `CUSTOMER` | Requires `Idempotency-Key` header |
| `GET` | `/api/orders/{id}` | `CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN` | Owner, restaurant, assigned rider, or admin |
| `POST` | `/api/orders/{id}/status` | `CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN` | Role & state enforced by `OrderStateMachine` |
| `GET` | `/api/orders/{id}/track` | `CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN` | SSE (`text/event-stream`); events `status`, `location`, `: keepalive`; supports `Authorization` header or `?access_token=` |
| `POST` | `/api/riders/{id}/location` | `RIDER`, `ADMIN` | Matching rider `{id}` or admin (`204`) |
| `GET` | `/api/riders/{id}/offers` | `RIDER`, `ADMIN` | Matching rider `{id}` or admin |
| `POST` | `/api/riders/{id}/offers/{offerId}/accept` | `RIDER`, `ADMIN` | Matching rider `{id}` or admin |
| `POST` | `/api/support/ask` | `CUSTOMER`, `ADMIN` | Customer's own orders (or latest); `order_id` required for admin |
| `GET` | `/api/admin/delays` | `ADMIN` | Counts and order IDs grouped by `DelayReason` |
| `GET` | `/docs`, `/v3/api-docs`, `/actuator/health` | Public | OpenAPI UI, schema, and health check |

### Test logins

The evaluation endpoint `POST /api/eval/actors` creates test riders, restaurants, and customers and returns 24-hour HS256 JWTs (`sub` = user ID, `roles` = `[role]`). It is disabled by default and requires `EVAL_ENABLED=true`.

There is no endpoint to mint an `ADMIN` token. Admin-only endpoints require an HS256 JWT signed with `JWT_SECRET` containing `roles: ["ADMIN"]`. Never expose the evaluation endpoint on a public deployment.

The following commands are for local development. The webhook secret shown is a dummy example; use your own configured secret and never commit production secrets.

Create test actors:
```bash
curl -s -X POST http://localhost:8080/api/eval/actors \
  -H "Content-Type: application/json" \
  -d '{"riders":2,"restaurants":1,"customers":1,"near":{"lat":12.9716,"lng":77.5946},"rider_capacity":2}'
```

End-to-end walkthrough:
```bash
# 1. Create order (CUSTOMER)
curl -s -X POST http://localhost:8080/api/orders \
  -H "Authorization: Bearer <CUSTOMER_TOKEN>" \
  -H "Idempotency-Key: demo-order-1" \
  -H "Content-Type: application/json" \
  -d '{"restaurant_id":<RESTAURANT_ID>,"items":[{"name":"Dosa","qty":1,"price":150.00}],"dropoff":{"lat":12.975,"lng":77.599}}'

# 2. Signed payment webhook (compute v1 = HMAC-SHA256("whsec_aiopen_r2_test", "<T>.<RAW_BODY>"))
T=$(date +%s)
BODY='{"id":"evt_demo_1","type":"payment.succeeded","data":{"order_id":<ORDER_ID>,"amount":150.00}}'
SIG=$(printf "%s.%s" "$T" "$BODY" | openssl dgst -sha256 -hmac "whsec_aiopen_r2_test" -hex | awk '{print $NF}')
curl -s -X POST http://localhost:8080/api/payments/webhook \
  -H "Content-Type: application/json" \
  -H "X-Signature: t=$T,v1=$SIG" \
  -d "$BODY"

# 3. Restaurant accepts order
curl -s -X POST http://localhost:8080/api/orders/<ORDER_ID>/status \
  -H "Authorization: Bearer <RESTAURANT_TOKEN>" \
  -H "Content-Type: application/json" \
  -d '{"status":"ACCEPTED"}'

# 4. Rider sends location ping
curl -s -X POST http://localhost:8080/api/riders/<RIDER_ID>/location \
  -H "Authorization: Bearer <RIDER_TOKEN>" \
  -H "Content-Type: application/json" \
  -d '{"lat":12.9720,"lng":77.5950}'

# 5. Restaurant marks READY (enqueues dispatch job)
curl -s -X POST http://localhost:8080/api/orders/<ORDER_ID>/status \
  -H "Authorization: Bearer <RESTAURANT_TOKEN>" \
  -H "Content-Type: application/json" \
  -d '{"status":"READY"}'

# 6. Rider polls offers
curl -s http://localhost:8080/api/riders/<RIDER_ID>/offers \
  -H "Authorization: Bearer <RIDER_TOKEN>"

# 7. Rider accepts offer
curl -s -X POST http://localhost:8080/api/riders/<RIDER_ID>/offers/<OFFER_ID>/accept \
  -H "Authorization: Bearer <RIDER_TOKEN>"

# 8. Rider picks up and delivers
curl -s -X POST http://localhost:8080/api/orders/<ORDER_ID>/status \
  -H "Authorization: Bearer <RIDER_TOKEN>" \
  -H "Content-Type: application/json" \
  -d '{"status":"PICKED_UP"}'

curl -s -X POST http://localhost:8080/api/orders/<ORDER_ID>/status \
  -H "Authorization: Bearer <RIDER_TOKEN>" \
  -H "Content-Type: application/json" \
  -d '{"status":"DELIVERED"}'

# 9. Customer live SSE tracking stream
curl -N "http://localhost:8080/api/orders/<ORDER_ID>/track?access_token=<CUSTOMER_TOKEN>"
```

### Feature status

| Item | Status | Notes |
| --- | --- | --- |
| M1 (Auth, roles, errors, OpenAPI) | Done | Stateless JWT resource server, unified `ApiError` handler, and `/docs` Swagger UI are implemented. |
| M2 (Order creation & idempotency) | Done | `POST /api/orders` computes `BigDecimal` totals, uses `ON CONFLICT (customer_id, idempotency_key) DO NOTHING`, and enforces `409 IDEMPOTENCY_KEY_REUSED`. |
| M3 (State machine & webhook) | Done | `OrderStateMachine` enforces transitions/roles with conditional `UPDATE`, and `PaymentService` verifies HMAC + 300s timestamp + `payment_events` dedupe. |
| M4 (Rider locations in Redis GEO) | Done | `POST /api/riders/{id}/location` updates `riders:geo` and `riders:lastseen`, with a 10s offline sweeper. |
| M5 (Dispatch worker & offers) | Done | `DispatchWorker` claims `dispatch_jobs` with `FOR UPDATE SKIP LOCKED`, reserves `riders.load`, expires 30s offers, and handles atomic acceptance. |
| M6 (Live SSE tracking & ETA) | Done | `GET /api/orders/{id}/track` streams `status` and `location` events with haversine ETA, `?access_token=`, 15s heartbeats, and `AFTER_COMMIT` pushes. |
| M7 (AI support & delay classifier) | Done | `POST /api/support/ask` and `GET /api/admin/delays` combine deterministic `DelayClassifier`, `SupportTools`, `GeminiLlmClient`, and template fallback. |
| G1 (Race & integration tests) | Done | Testcontainers tests verify concurrent idempotency, 20-thread offer acceptance, concurrent job locking, state machine, webhook, tracking, and support. |
| G2 (Load simulator) | Implemented | Configurable rider/order simulation with run isolation, stale-offer reporting, transition-failure tracking, and shutdown synchronization. |
| Batching | Not done | Riders have `capacity`/`load` for concurrent orders, but multi-order route batching is not implemented. |
| Surge-aware | Not done | No surge pricing or demand-weighted dispatch is implemented. |
| Rate limiting | Not done | No HTTP or Redis rate limiting is implemented. |

---

## 5. Environment Variables

- `PORT`
- `DB_URL`
- `DB_USER`
- `DB_PASSWORD`
- `REDIS_URL`
- `JWT_SECRET`
- `WEBHOOK_SECRET`
- `EVAL_ENABLED`
- `APP_RIDER_OFFLINE_SECONDS`
- `APP_DISPATCH_RADIUS_KM`
- `APP_OFFER_TTL_SECONDS`
- `APP_RIDER_SPEED_KMH`
- `APP_LLM_PROVIDER`
- `APP_LLM_API_KEY`
- `APP_LLM_MODEL`
- `APP_LLM_ENABLED`

**Test hook notes:**
- Set `EVAL_ENABLED=true` to expose `POST /api/eval/actors` for seeding riders, restaurants, customers, and JWTs.
- Default local/test webhook signing secret is `WEBHOOK_SECRET=whsec_aiopen_r2_test`.

---

## 6. Running Locally & Testing

Start PostgreSQL and Redis:
```bash
docker compose up -d
```

Run the application:
```bash
./mvnw spring-boot:run
```

Run the test suite (requires Docker for Testcontainers):
```bash
./mvnw test
```

Run the end-to-end load simulator (Node.js 18+):
```bash
node scripts/simulator.mjs http://localhost:8080
```
Optional simulator env vars: `ORDERS`, `RIDERS`, `SPREAD`, `WAIT`, `WEBHOOK_SECRET`.

---

## 7. Known Limitations

- **Free-tier cold start**: On Render's free tier, the first request after idle spin-down incurs JVM + Flyway startup latency.
- **Single-instance design**: `@Scheduled` workers (`DispatchWorker`, `RiderLocationService.sweepOfflineRiders`, `TrackingRegistry` push/heartbeat loops) and the SSE registry assume a single app instance or low instance count.
- **In-memory SSE registry**: Open `SseEmitter` connections live in process memory (`ConcurrentHashMap`); restarting the server drops active streams (clients reconnect and receive the current state immediately).

---

## AI usage log

AI tools, including ChatGPT and Antigravity, were used as development assistants during this project.

They assisted with debugging, reviewing implementation approaches, refining the load simulator, and improving technical documentation. All generated suggestions were reviewed and integrated as part of the development process. The project implementation, testing, and final engineering decisions remain the responsibility of the author.
