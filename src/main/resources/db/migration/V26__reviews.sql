-- The reviews the website shows. MARKETPLACE rows are what the marketplace poll learned, keyed by the marketplace's own review id;
-- IMPORTED rows are staff uploads, keyed by the hash of their normalised content so a repeated upload is a no-op. The buyer's
-- marketplace id is never stored. A row without body is a review the feed saw before this table existed: it is never public until
-- the next complete marketplace answer fills it. DELETED is terminal and keeps no content, so the row itself is the tombstone
-- that stops a later poll or upload from bringing the review back.
CREATE TABLE reviews (
    id                BIGSERIAL PRIMARY KEY,
    origin            VARCHAR(16)  NOT NULL,
    marketplace       VARCHAR(16),
    review_ref        VARCHAR(20),
    listing_ref       VARCHAR(20),
    import_hash       CHAR(64),
    product_id        BIGINT       CONSTRAINT fk_reviews_product_id__id REFERENCES products (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    rating            SMALLINT,
    body              TEXT,
    author_name       VARCHAR(64),
    reviewed_at       TIMESTAMPTZ,
    sort_at           TIMESTAMPTZ  NOT NULL,
    source_url        VARCHAR(512),
    verified_buyer    BOOLEAN      NOT NULL DEFAULT FALSE,
    state             VARCHAR(16)  NOT NULL DEFAULT 'VISIBLE',
    moderated_at      TIMESTAMPTZ,
    moderated_by      BIGINT       CONSTRAINT fk_reviews_moderated_by__id REFERENCES subjects (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    moderation_reason VARCHAR(500),
    delisted_at       TIMESTAMPTZ,
    first_seen_at     TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at        TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT reviews_origin CHECK (origin IN ('MARKETPLACE', 'IMPORTED')),
    CONSTRAINT reviews_state CHECK (state IN ('VISIBLE', 'HIDDEN', 'DELETED')),
    CONSTRAINT reviews_marketplace CHECK (marketplace IN ('BUILTBYBIT', 'SPIGOTMC', 'POLYMART')),
    CONSTRAINT reviews_rating CHECK (rating BETWEEN 1 AND 5),
    CONSTRAINT reviews_body_length CHECK (char_length(body) <= 10000),
    CONSTRAINT reviews_origin_shape CHECK (
        (origin = 'MARKETPLACE' AND marketplace IS NOT NULL AND review_ref IS NOT NULL AND listing_ref IS NOT NULL
            AND import_hash IS NULL AND product_id IS NOT NULL)
        OR (origin = 'IMPORTED' AND import_hash IS NOT NULL AND marketplace IS NULL AND review_ref IS NULL
            AND listing_ref IS NULL AND NOT verified_buyer)
    ),
    CONSTRAINT reviews_deleted_keeps_nothing CHECK (
        state <> 'DELETED' OR (body IS NULL AND author_name IS NULL AND rating IS NULL AND source_url IS NULL)
    ),
    CONSTRAINT reviews_imported_has_body CHECK (origin <> 'IMPORTED' OR state = 'DELETED' OR body IS NOT NULL),
    CONSTRAINT reviews_marketplace_ref UNIQUE (marketplace, review_ref),
    CONSTRAINT reviews_import_hash UNIQUE (import_hash)
);

-- Newest first with the id as tie-break; Postgres reads an ascending index backwards for the DESC keyset queries.
CREATE INDEX reviews_state_sort ON reviews (state, sort_at, id);
CREATE INDEX reviews_product_state_sort ON reviews (product_id, state, sort_at, id);

INSERT INTO reviews (origin, marketplace, review_ref, listing_ref, product_id, sort_at, first_seen_at, state)
SELECT 'MARKETPLACE', marketplace, review_ref, listing_ref, product_id, created_at, created_at, 'VISIBLE'
FROM review_feed_entries
ON CONFLICT DO NOTHING;

ALTER TABLE audit_log DROP CONSTRAINT audit_log_target_kind;
ALTER TABLE audit_log ADD CONSTRAINT audit_log_target_kind CHECK (target_kind IN ('PRODUCT', 'LICENSE', 'USER', 'ACCESS', 'REVIEW'));
