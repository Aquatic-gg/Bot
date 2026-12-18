-- The latest version a marketplace reports for a product's listing. The row keeps the last good value: a failed check only moves
-- attempted_at and failure, so the public payload can still show the version with a stale flag. resource_id is the listing's
-- resource when the value was read; a row whose resource_id is not the listing's current one is never shown. No URL of the
-- marketplace is stored, the public link is the listing page staff stored.
CREATE TABLE marketplace_versions (
    product_id   BIGINT      NOT NULL CONSTRAINT fk_marketplace_versions_product_id__id REFERENCES products (id) ON DELETE CASCADE ON UPDATE RESTRICT,
    marketplace  VARCHAR(16) NOT NULL,
    resource_id  VARCHAR(20) NOT NULL,
    version      VARCHAR(64),
    released_at  TIMESTAMPTZ,
    checked_at   TIMESTAMPTZ,
    attempted_at TIMESTAMPTZ NOT NULL,
    failure      VARCHAR(32),
    CONSTRAINT pk_marketplace_versions PRIMARY KEY (product_id, marketplace),
    CONSTRAINT marketplace_versions_marketplace CHECK (marketplace IN ('BUILTBYBIT', 'SPIGOTMC', 'POLYMART'))
);
