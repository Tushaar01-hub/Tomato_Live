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
