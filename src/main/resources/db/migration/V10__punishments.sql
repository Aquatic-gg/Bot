-- Staff punishments. LICENSE_SUSPEND and BLACKLIST withhold roles (the reconciler asks for them as access blocks), the
-- other types are records other features read. A row is active while ended_at is NULL and expires_at has not passed;
-- the sweep marks a passed one LAPSED, a pardon marks it PARDONED.
CREATE TABLE punishments (
    id              BIGSERIAL PRIMARY KEY,
    user_discord_id BIGINT      NOT NULL,
    type            VARCHAR(16) NOT NULL,
    product_id      BIGINT CONSTRAINT fk_punishments_product_id__id REFERENCES products (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at      TIMESTAMPTZ,
    ended_at        TIMESTAMPTZ,
    end_kind        VARCHAR(8),
    CONSTRAINT punishments_type CHECK (type IN ('WARN', 'MUTE', 'TICKET_BAN', 'LICENSE_SUSPEND', 'BLACKLIST')),
    CONSTRAINT punishments_end_kind CHECK (end_kind IN ('PARDONED', 'LAPSED')),
    CONSTRAINT punishments_ended CHECK ((ended_at IS NULL) = (end_kind IS NULL))
);

CREATE INDEX punishments_open_user ON punishments (user_discord_id) WHERE ended_at IS NULL;
CREATE INDEX punishments_open_expiry ON punishments (expires_at) WHERE ended_at IS NULL AND expires_at IS NOT NULL;

-- A payment a blacklist covers, so the same payment cannot verify again under another account. The rows go with the
-- punishment; several punishments may name one payment, so one pardon frees only its own rows.
CREATE TABLE blacklisted_payments (
    marketplace   VARCHAR(16) NOT NULL,
    payment_ref   VARCHAR(64) NOT NULL,
    punishment_id BIGINT      NOT NULL CONSTRAINT fk_blacklisted_payments_punishment_id__id REFERENCES punishments (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT pk_blacklisted_payments PRIMARY KEY (marketplace, payment_ref, punishment_id)
);
