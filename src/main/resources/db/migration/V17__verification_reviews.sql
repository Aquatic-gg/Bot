-- A member's manual proof of a purchase, waiting for staff or decided by them. Only metadata of the proof is kept (name, type,
-- size, Discord link); the file itself is never copied. user_discord_id is the claimant, cleared with the licenses when a
-- person is erased. A PENDING review is unique per member and product, and one payment is approved for one review only.
CREATE TABLE verification_reviews (
    id              BIGSERIAL PRIMARY KEY,
    user_discord_id BIGINT       NOT NULL,
    marketplace     VARCHAR(16)  NOT NULL,
    product_id      BIGINT       NOT NULL CONSTRAINT fk_verification_reviews_product_id__id REFERENCES products (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    payment_ref     VARCHAR(64),
    note            VARCHAR(300),
    proof_name      VARCHAR(100) NOT NULL,
    proof_type      VARCHAR(40)  NOT NULL,
    proof_size      INT          NOT NULL,
    proof_url       VARCHAR(512) NOT NULL,
    status          VARCHAR(16)  NOT NULL,
    message_id      BIGINT,
    decided_by      BIGINT,
    decided_at      TIMESTAMPTZ,
    license_id      BIGINT       CONSTRAINT fk_verification_reviews_license_id__id REFERENCES licenses (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT verification_reviews_marketplace CHECK (marketplace IN ('BUILTBYBIT', 'SPIGOTMC', 'POLYMART')),
    CONSTRAINT verification_reviews_payment_ref CHECK (payment_ref IS NULL OR payment_ref ~ '^[A-Za-z0-9_-]{1,64}$'),
    CONSTRAINT verification_reviews_proof_size CHECK (proof_size BETWEEN 1 AND 8388608),
    CONSTRAINT verification_reviews_status CHECK (status IN ('PENDING', 'APPROVED', 'DENIED', 'DISCARDED'))
);

CREATE UNIQUE INDEX verification_reviews_pending ON verification_reviews (user_discord_id, marketplace, product_id)
    WHERE status = 'PENDING';
CREATE UNIQUE INDEX verification_reviews_approved_payment ON verification_reviews (marketplace, payment_ref)
    WHERE status = 'APPROVED' AND payment_ref IS NOT NULL;
CREATE INDEX verification_reviews_user_pending ON verification_reviews (user_discord_id)
    WHERE status = 'PENDING';
