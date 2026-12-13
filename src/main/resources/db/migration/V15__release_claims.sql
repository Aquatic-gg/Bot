-- One row per announced release of a product. The key (product, tag) is claimed before anything is posted, so a
-- redelivery, a replayed request or two webhooks for one tag announce once. The text is kept with the claim, already
-- shortened, so a post that failed or was interrupted by a restart can be retried without the original request.
CREATE TABLE release_claims (
    product_id   BIGINT        NOT NULL CONSTRAINT fk_release_claims_product_id__id REFERENCES products (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    tag          VARCHAR(100)  NOT NULL,
    delivery_id  VARCHAR(64),
    title        VARCHAR(256)  NOT NULL,
    body         VARCHAR(4000) NOT NULL,
    url          VARCHAR(300),
    published_at TIMESTAMPTZ   NOT NULL,
    status       VARCHAR(16)   NOT NULL,
    attempts     INTEGER       NOT NULL,
    message_id   BIGINT,
    claimed_at   TIMESTAMPTZ   NOT NULL,
    posted_at    TIMESTAMPTZ,
    CONSTRAINT pk_release_claims PRIMARY KEY (product_id, tag),
    CONSTRAINT release_claims_status CHECK (status IN ('PENDING', 'POSTED', 'DROPPED'))
);

CREATE INDEX release_claims_pending ON release_claims (claimed_at) WHERE status = 'PENDING';
