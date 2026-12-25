CREATE TABLE offers (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    order_id   BIGINT NOT NULL REFERENCES orders (id),
    rider_id   BIGINT NOT NULL REFERENCES users (id),
    status     TEXT NOT NULL CHECK (status IN ('PENDING', 'ACCEPTED', 'EXPIRED', 'CANCELLED')),
    expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX offers_live_order_uidx
    ON offers (order_id)
    WHERE status IN ('PENDING', 'ACCEPTED');

CREATE TABLE dispatch_jobs (
    id       BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    order_id BIGINT NOT NULL UNIQUE REFERENCES orders (id),
    status   TEXT NOT NULL CHECK (status IN ('PENDING', 'DONE')),
    run_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    attempts INTEGER NOT NULL DEFAULT 0
);
