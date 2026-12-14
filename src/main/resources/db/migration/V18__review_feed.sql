-- One row per marketplace review the feed knows, keyed by the marketplace's own review id. The row is claimed (PENDING) before
-- the post and marked POSTED after it, so a restart or a second pass never posts a review twice. Only ids and the hash of
-- the rendered card are kept: no review text and no reviewer id. SEEDED rows are the reviews that existed when the feed first
-- looked at a listing; they are never posted. HIDDEN is a message staff deleted, REMOVED a review the marketplace no longer lists.
CREATE TABLE review_feed_entries (
    marketplace  VARCHAR(16) NOT NULL,
    review_ref   VARCHAR(20) NOT NULL,
    listing_ref  VARCHAR(20) NOT NULL,
    product_id   BIGINT      NOT NULL CONSTRAINT fk_review_feed_entries_product_id__id REFERENCES products (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    state        VARCHAR(16) NOT NULL,
    channel_id   BIGINT,
    message_id   BIGINT,
    content_hash CHAR(64),
    misses       SMALLINT    NOT NULL DEFAULT 0,
    attempts     SMALLINT    NOT NULL DEFAULT 0,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_review_feed_entries PRIMARY KEY (marketplace, review_ref),
    CONSTRAINT review_feed_entries_marketplace CHECK (marketplace IN ('BUILTBYBIT', 'SPIGOTMC', 'POLYMART')),
    CONSTRAINT review_feed_entries_state CHECK (state IN ('SEEDED', 'PENDING', 'POSTED', 'HIDDEN', 'REMOVED', 'FAILED')),
    CONSTRAINT review_feed_entries_misses CHECK (misses BETWEEN 0 AND 10),
    CONSTRAINT review_feed_entries_attempts CHECK (attempts BETWEEN 0 AND 10),
    CONSTRAINT review_feed_entries_message UNIQUE (message_id)
);

CREATE INDEX review_feed_entries_listing ON review_feed_entries (marketplace, listing_ref);

-- The listings whose existing reviews were recorded silently; a listing without a row here is seeded, not posted, on its first pass.
CREATE TABLE review_feed_sources (
    marketplace VARCHAR(16) NOT NULL,
    listing_ref VARCHAR(20) NOT NULL,
    seeded_at   TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_review_feed_sources PRIMARY KEY (marketplace, listing_ref),
    CONSTRAINT review_feed_sources_marketplace CHECK (marketplace IN ('BUILTBYBIT', 'SPIGOTMC', 'POLYMART'))
);
