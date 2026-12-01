CREATE TABLE product_import_grants (
    challenge char(64) PRIMARY KEY,
    user_id bigint NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
    approval_deadline_ms bigint NOT NULL,
    expires_at timestamptz NOT NULL
);
