ALTER TABLE checkout_orders
    ADD COLUMN tracking_number varchar(120),
    ADD COLUMN shipped_at timestamptz,
    ADD CONSTRAINT checkout_orders_shipment_status CHECK (
        (shipped_at IS NULL AND tracking_number IS NULL)
        OR (shipped_at IS NOT NULL AND tracking_number IS NOT NULL AND status = 'paid')
    );

CREATE INDEX checkout_orders_ready_to_ship
    ON checkout_orders (order_id DESC)
    WHERE status = 'paid' AND shipped_at IS NULL;
