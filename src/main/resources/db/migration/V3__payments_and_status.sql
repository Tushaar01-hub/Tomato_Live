ALTER TABLE orders
    ADD COLUMN payment_status TEXT NOT NULL DEFAULT 'PENDING'
        CHECK (payment_status IN ('PENDING', 'PAID'));

CREATE TABLE payment_events (
    id         TEXT PRIMARY KEY,
    order_id   BIGINT NOT NULL REFERENCES orders (id),
    amount     NUMERIC(12, 2) NOT NULL CHECK (amount >= 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
