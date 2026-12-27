# Architecture

## System Overview

```mermaid
graph TD
    Clients["Clients (Customer / Restaurant / Rider / Admin / Webhook)"]
    Auth["auth (JWT Resource Server)"]
    Eval["eval (POST /api/eval/actors)"]
    Order["order (Orders & State Machine)"]
    Payment["payment (Signed Webhook)"]
    Rider["rider (Location Ping & Sweeper)"]
    Dispatch["dispatch (Offers & DispatchWorker)"]
    Tracking["tracking (TrackingRegistry SSE & ETA)"]
    Support["support (SupportService & DelayClassifier)"]
    PG[("PostgreSQL (Flyway V1-V6)")]
    Redis[("Redis (riders:geo, riders:lastseen)")]
    LLM["Gemini API (Optional, 10s timeout)"]

    Clients --> Auth
    Auth --> Order
    Auth --> Rider
    Auth --> Dispatch
    Auth --> Tracking
    Auth --> Support
    Clients --> Eval
    Clients --> Payment

    Eval --> PG
    Order --> PG
    Order -->|"OrderChangedEvent (AFTER_COMMIT)"| Tracking
    Payment --> PG
    Rider --> Redis
    Dispatch --> PG
    Dispatch -->|"findNearestOnline"| Rider
    Dispatch -->|"OrderChangedEvent (AFTER_COMMIT)"| Tracking
    Tracking --> PG
    Tracking -->|"getLocation (2s loop)"| Rider
    Support --> PG
    Support --> Rider
    Support --> Tracking
    Support -->|"RestClient"| LLM
```

---

## Data Model (Flyway V1–V6)

- **`users`**: `id` (`IDENTITY PK`), `role` (`CUSTOMER | RESTAURANT | RIDER`), `lat`, `lng` (nullable, populated for restaurants).
- **`riders`**: `id` (`PK REFERENCES users(id)`), `capacity` (`>= 0`), `load` (`>= 0`, `CHECK (load <= capacity)`).
- **`orders`**: `id` (`IDENTITY PK`), `status` (`PLACED | ACCEPTED | READY | PICKED_UP | DELIVERED | CANCELLED`), `payment_status` (`PENDING | PAID`), `total` (`NUMERIC(12,2) >= 0`), `customer_id`, `restaurant_id`, `rider_id` (nullable), `idempotency_key`, `pickup_lat/lng`, `dropoff_lat/lng`, `request_hash`, `items` (`JSONB`), `created_at`.
  - **Idempotency constraint**: `UNIQUE (customer_id, idempotency_key)`.
- **`payment_events`**: `id` (`TEXT PK`), `order_id` (`REFERENCES orders(id)`), `amount` (`NUMERIC(12,2) >= 0`), `created_at`.
- **`offers`**: `id` (`IDENTITY PK`), `order_id`, `rider_id`, `status` (`PENDING | ACCEPTED | EXPIRED | CANCELLED`), `expires_at`, `created_at`.
  - **Partial unique index**: `offers_live_order_uidx` on `(order_id) WHERE status IN ('PENDING', 'ACCEPTED')` — guarantees at most one live offer per order.
  - **Rider poll index**: `offers_rider_pending_idx` on `(rider_id, id) INCLUDE (order_id, expires_at) WHERE status = 'PENDING'`.
- **`dispatch_jobs`**: `id` (`IDENTITY PK`), `order_id` (`UNIQUE REFERENCES orders(id)`), `status` (`PENDING | DONE`), `run_at`, `attempts`.
- **`order_status_history`**: `id` (`IDENTITY PK`), `order_id` (`REFERENCES orders(id)`), `status`, `at`.
  - **Index**: `order_status_history_order_at_idx` on `(order_id, at DESC)`.

---

## Order State Machine

Enforced in `OrderStateMachine` with a single transition table and conditional `UPDATE orders SET status = :to WHERE id = :id AND status = :from`:

| From | To | Allowed Actors | Extra Rule |
| --- | --- | --- | --- |
| `PLACED` | `ACCEPTED` | Owning `RESTAURANT`, `ADMIN` | Requires `payment_status = 'PAID'` (else `409 PAYMENT_REQUIRED`) |
| `ACCEPTED` | `READY` | Owning `RESTAURANT`, `ADMIN` | Enqueues `dispatch_jobs` in same transaction |
| `READY` | `PICKED_UP` | Assigned `RIDER`, `ADMIN` | — |
| `PICKED_UP` | `DELIVERED` | Assigned `RIDER`, `ADMIN` | Releases rider `load` |
| `PLACED`, `ACCEPTED` | `CANCELLED` | Owning `CUSTOMER`, `ADMIN` | Expires pending offers / releases `load` |
| `READY` | `CANCELLED` | `ADMIN` | Expires pending offers / releases `load` |

All other transitions (including self-transitions) return `409 ILLEGAL_TRANSITION`; unauthorized callers receive `403 FORBIDDEN`.

---

## Trade-offs

- **PostgreSQL `dispatch_jobs` table instead of a message broker**: Keeps order state transition and job enqueueing in one ACID transaction without operating RabbitMQ/Kafka. Claimed with `LIMIT 1 FOR UPDATE SKIP LOCKED` in short `TransactionTemplate` transactions. Trade-off: 1-second polling latency (`@Scheduled(fixedDelay = 1000)`).
- **Capacity reserved at offer time**: `riders.load` is incremented (`WHERE load < capacity`) when creating a `PENDING` offer and released on expiry, cancellation, or delivery. Prevents overbooking across concurrent dispatch runs, at the cost of holding capacity for up to `app.offer-ttl-seconds` (30s) if a rider ignores an offer.
- **Redis GEO with no Postgres writes per ping**: `POST /api/riders/{id}/location` runs `GEOADD` and `ZADD` over Lettuce's shared native connection without touching Postgres. Trade-off: rider positions are ephemeral in Redis and expire after `app.rider-offline-seconds` (60s).
- **In-memory SSE registry (`TrackingRegistry`)**: Uses `ConcurrentHashMap<Long, CopyOnWriteArrayList<TrackedEmitter>>` with cached order state, `AFTER_COMMIT` status pushes, and 2-second Redis-only location loops. Avoids external pub/sub infrastructure, assuming a single app instance.
- **LLM support with deterministic fallback**: `SupportService` uses `DelayClassifier` and `SupportTools` so `status` and `delay_reason` always come from Postgres/Java, and falls back to a fixed template if the LLM is disabled, unconfigured, errors, or hits the 10-second `RestClient` timeout.
