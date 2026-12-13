-- A marketplace purchase linked to the license it gave. The payment is the one-claim key: a second member naming the same
-- (marketplace, payment_ref) is refused, and the same reference is what a refund blacklists. The poller walks the ACTIVE rows
-- by id and counts the answers that did not list the purchase (misses) before it takes a license back. A REFUNDED row whose
-- blacklisted_at is still NULL is a blacklist the poller has yet to retry.
CREATE TABLE marketplace_purchases (
    id              BIGSERIAL PRIMARY KEY,
    marketplace     VARCHAR(16) NOT NULL,
    payment_ref     VARCHAR(64) NOT NULL,
    buyer_ref       VARCHAR(64) NOT NULL,
    product_id      BIGINT      NOT NULL CONSTRAINT fk_marketplace_purchases_product_id__id REFERENCES products (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    license_id      BIGINT      NOT NULL CONSTRAINT fk_marketplace_purchases_license_id__id REFERENCES licenses (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    state           VARCHAR(16) NOT NULL,
    last_expires_at TIMESTAMPTZ,
    misses          SMALLINT    NOT NULL DEFAULT 0,
    first_missed_at TIMESTAMPTZ,
    last_seen_at    TIMESTAMPTZ,
    blacklisted_at  TIMESTAMPTZ,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT marketplace_purchases_marketplace CHECK (marketplace IN ('BUILTBYBIT', 'SPIGOTMC', 'POLYMART')),
    CONSTRAINT marketplace_purchases_state CHECK (state IN ('ACTIVE', 'EXPIRED', 'REFUNDED')),
    CONSTRAINT marketplace_purchases_misses CHECK (misses BETWEEN 0 AND 10),
    CONSTRAINT marketplace_purchases_license UNIQUE (license_id),
    CONSTRAINT marketplace_purchases_payment UNIQUE (marketplace, payment_ref)
);

CREATE INDEX marketplace_purchases_buyer ON marketplace_purchases (marketplace, buyer_ref);
CREATE INDEX marketplace_purchases_tracked ON marketplace_purchases (marketplace, id)
    WHERE state = 'ACTIVE' OR (state = 'REFUNDED' AND blacklisted_at IS NULL);

-- Where the poller of a marketplace stopped and until when a rate limit pauses it, so a restart neither repeats the pass
-- nor ignores the pause.
CREATE TABLE marketplace_poll_state (
    marketplace  VARCHAR(16) PRIMARY KEY,
    cursor_id    BIGINT      NOT NULL DEFAULT 0,
    paused_until TIMESTAMPTZ,
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT marketplace_poll_state_marketplace CHECK (marketplace IN ('BUILTBYBIT', 'SPIGOTMC', 'POLYMART'))
);
