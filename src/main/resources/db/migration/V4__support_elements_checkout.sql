ALTER TABLE checkout_orders
    ADD COLUMN checkout_ui text NOT NULL DEFAULT 'hosted',
    DROP CONSTRAINT checkout_orders_check1,
    ADD CONSTRAINT checkout_orders_session_reference CHECK (
        (checkout_ui = 'hosted' AND (stripe_session_id IS NULL) = (stripe_checkout_url IS NULL))
        OR (checkout_ui = 'elements' AND stripe_checkout_url IS NULL)
    );
