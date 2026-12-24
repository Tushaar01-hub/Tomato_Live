CREATE TABLE users (
    id   BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    role TEXT NOT NULL CHECK (role IN ('CUSTOMER', 'RESTAURANT', 'RIDER'))
);

CREATE TABLE riders (
    id       BIGINT PRIMARY KEY REFERENCES users (id),
    capacity INTEGER NOT NULL CHECK (capacity >= 0),
    load     INTEGER NOT NULL DEFAULT 0 CHECK (load >= 0),
    CHECK (load <= capacity)
);

CREATE TABLE orders (
    id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    status           TEXT NOT NULL DEFAULT 'PLACED'
                         CHECK (status IN ('PLACED', 'ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED', 'CANCELLED')),
    total            NUMERIC(12, 2) NOT NULL CHECK (total >= 0),
    customer_id      BIGINT NOT NULL REFERENCES users (id),
    restaurant_id    BIGINT NOT NULL REFERENCES users (id),
    idempotency_key  TEXT NOT NULL,
    UNIQUE (customer_id, idempotency_key)
);
