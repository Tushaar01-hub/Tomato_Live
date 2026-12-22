# Tomato Live: order dispatch and live tracking backend

## Stack
Java 21, Spring Boot, Maven, PostgreSQL (JdbcClient, plain SQL, no JPA), Flyway,
Redis (GEO), Spring Security with JWT, SSE, springdoc, Testcontainers, deployed on Render with Docker.

## Modules (one deployable)
auth, order, payment, rider, dispatch, tracking, support, eval, common

## Contract (do not rename paths or fields)
- POST /api/orders (header Idempotency-Key)
- POST /api/orders/{id}/status
- POST /api/riders/{id}/location
- GET  /api/riders/{id}/offers -> {"offers":[{"offer_id","order_id"}]}
- POST /api/riders/{id}/offers/{offerId}/accept
- GET  /api/orders/{id}  (JSON includes id, status, total)
- GET  /api/orders/{id}/track  (SSE)
- POST /api/payments/webhook
  body {"id","type":"payment.succeeded","data":{"order_id","amount"}}
  header X-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256(secret, "<t>.<raw body>")>
- POST /api/support/ask
- POST /api/eval/actors (only when the env flag is on)
  request {"riders","restaurants","customers","near":{"lat","lng"},"rider_capacity"}
  response {"riders":[{"id","token","capacity"}],"restaurants":[{"id","token"}],"customers":[{"id","token"}]}
- OpenAPI docs at /docs

## Rules
- States: PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED, plus cancellation. Reject all other moves.
- An order cannot be ACCEPTED until payment has succeeded.
- Dispatch runs in a worker from a job table, never inside the HTTP request.
- One order never goes to two riders. A rider never exceeds capacity.
- Offers expire after 30 seconds. Riders silent for 60 seconds are offline.
- One error format for every endpoint. Validate all input.
- Secrets come from environment variables.

## How to work with me
- Do one small task at a time and show a plan before writing code.
- After each task, explain the code in simple words and tell me how to test it.
- Do not add libraries or features I did not ask for.
- Never edit pom.xml, application.yml, docker-compose.yml or Dockerfile. I manage config and packages; tell me what to change.
