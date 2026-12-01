CREATE TABLE product_publications (
    request_id uuid PRIMARY KEY,
    fingerprint char(64) NOT NULL,
    product_id bigint NOT NULL REFERENCES product(product_id) ON DELETE CASCADE
);
