-- Keep license history for the product slug guard and ended grants for swap quotas.
ALTER TABLE licenses ALTER COLUMN holder_discord_id DROP NOT NULL;
ALTER TABLE subuser_grants ALTER COLUMN subuser_discord_id DROP NOT NULL;
ALTER TABLE subuser_grants ADD CONSTRAINT subuser_anonymous_ended CHECK (subuser_discord_id IS NOT NULL OR status = 'ENDED');

CREATE TABLE erasure_requests (
    id              BIGSERIAL PRIMARY KEY,
    discord_user_id BIGINT NOT NULL UNIQUE,
    expires_at      TIMESTAMPTZ NOT NULL
);

-- No reverse link to a member, buyer or license. Erasure cannot make a payment claimable again.
CREATE TABLE erased_payments (
    digest VARCHAR(64) PRIMARY KEY
);

-- Messages in open threads can enter storage later, when the thread closes.
CREATE TABLE erasure_cutoffs (
    digest VARCHAR(64) PRIMARY KEY,
    erased_at TIMESTAMPTZ NOT NULL
);
