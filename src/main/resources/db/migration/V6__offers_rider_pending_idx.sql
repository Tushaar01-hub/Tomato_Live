CREATE INDEX offers_rider_pending_idx
    ON offers (rider_id, id)
    INCLUDE (order_id, expires_at)
    WHERE status = 'PENDING';
