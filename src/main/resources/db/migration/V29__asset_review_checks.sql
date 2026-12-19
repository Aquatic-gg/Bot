-- The last "check my review" of a member per product and marketplace, kept only when the marketplace was asked.
-- No buyer reference, resource id or review text is stored: time and outcome only.
CREATE TABLE asset_review_checks (
    id                BIGSERIAL PRIMARY KEY,
    member_discord_id BIGINT      NOT NULL,
    product_id        BIGINT      NOT NULL CONSTRAINT fk_asset_review_checks_product_id__id REFERENCES products (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    marketplace       VARCHAR(16) NOT NULL,
    outcome           VARCHAR(24) NOT NULL,
    checked_at        TIMESTAMPTZ NOT NULL,
    CONSTRAINT asset_review_checks_marketplace CHECK (marketplace IN ('BUILTBYBIT', 'SPIGOTMC', 'POLYMART')),
    CONSTRAINT asset_review_checks_outcome CHECK (outcome IN ('GRANTED', 'NOT_REVIEWED', 'LOOKUP_UNAVAILABLE'))
);

CREATE UNIQUE INDEX asset_review_checks_key ON asset_review_checks (member_discord_id, product_id, marketplace);
CREATE INDEX asset_review_checks_product ON asset_review_checks (product_id);
