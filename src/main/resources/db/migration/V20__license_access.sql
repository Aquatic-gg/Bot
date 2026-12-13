-- Per-product access rules: how long a license keeps its roles after it expires, and how a holder may share it.
-- A product without a row uses the defaults of the application (no grace, no subusers).
CREATE TABLE product_access_policy (
    product_id        BIGINT      NOT NULL CONSTRAINT fk_product_access_policy_product_id__id REFERENCES products (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    grace_hours       INTEGER     NOT NULL DEFAULT 0,
    subuser_role_id   BIGINT,
    subuser_limit     INTEGER     NOT NULL DEFAULT 0,
    swap_limit        INTEGER     NOT NULL DEFAULT 3,
    swap_window_days  INTEGER     NOT NULL DEFAULT 30,
    CONSTRAINT pk_product_access_policy PRIMARY KEY (product_id),
    CONSTRAINT product_access_policy_subuser_role_id_unique UNIQUE (subuser_role_id),
    CONSTRAINT product_access_policy_grace CHECK (grace_hours BETWEEN 0 AND 720),
    CONSTRAINT product_access_policy_limit CHECK (subuser_limit BETWEEN 0 AND 10),
    CONSTRAINT product_access_policy_swap_limit CHECK (swap_limit BETWEEN 0 AND 50),
    CONSTRAINT product_access_policy_swap_window CHECK (swap_window_days BETWEEN 1 AND 365)
);

-- One row per notice already claimed for a given expiry date, so a restart neither repeats nor skips it and a renewal
-- (a new expires_at) arms the notices again.
CREATE TABLE license_notices (
    license_id BIGINT      NOT NULL CONSTRAINT fk_license_notices_license_id__id REFERENCES licenses (id) ON DELETE CASCADE ON UPDATE RESTRICT,
    kind       VARCHAR(16) NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    claimed_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    delivered  BOOLEAN     NOT NULL,
    CONSTRAINT pk_license_notices PRIMARY KEY (license_id, kind, expires_at),
    CONSTRAINT license_notices_kind CHECK (kind IN ('WARN_7D', 'WARN_1D', 'EXPIRED'))
);

-- A holder shares a license with a subuser; the row is kept after it ends, it is the history the swap quota counts.
CREATE TABLE subuser_grants (
    id                 BIGSERIAL PRIMARY KEY,
    license_id         BIGINT      NOT NULL CONSTRAINT fk_subuser_grants_license_id__id REFERENCES licenses (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    subuser_discord_id BIGINT      NOT NULL,
    status             VARCHAR(8)  NOT NULL,
    invited_at         TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    accepted_at        TIMESTAMPTZ,
    ended_at           TIMESTAMPTZ,
    end_kind           VARCHAR(16),
    CONSTRAINT subuser_grants_status CHECK (status IN ('PENDING', 'ACTIVE', 'ENDED')),
    CONSTRAINT subuser_grants_end_kind CHECK (end_kind IN ('REMOVED', 'DECLINED', 'EXPIRED', 'LICENSE_ENDED')),
    CONSTRAINT subuser_grants_ended CHECK ((status = 'ENDED') = (ended_at IS NOT NULL AND end_kind IS NOT NULL))
);

CREATE UNIQUE INDEX subuser_grants_open ON subuser_grants (license_id, subuser_discord_id) WHERE status <> 'ENDED';
CREATE INDEX subuser_grants_subuser ON subuser_grants (subuser_discord_id);

-- The expiry sweep looks only at licenses that can still lapse.
CREATE INDEX licenses_expiry ON licenses (expires_at) WHERE status = 'ACTIVE' AND expires_at IS NOT NULL;

-- A role is either the role a product gives its holders or the role it gives their subusers, never both: the
-- reconciler would otherwise take from one group what it gives the other. The advisory lock serialises the two checks.
CREATE FUNCTION product_access_policy_role_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.subuser_role_id IS NOT NULL THEN
        PERFORM pg_advisory_xact_lock(hashtext('product_role_use'));
        IF EXISTS (SELECT 1 FROM products WHERE discord_role_id = NEW.subuser_role_id) THEN
            RAISE EXCEPTION 'role_in_use: role % is a product role', NEW.subuser_role_id USING ERRCODE = 'integrity_constraint_violation';
        END IF;
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER product_access_policy_role_unshared
    BEFORE INSERT OR UPDATE OF subuser_role_id ON product_access_policy
    FOR EACH ROW EXECUTE FUNCTION product_access_policy_role_guard();

CREATE FUNCTION products_role_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.discord_role_id IS NOT NULL THEN
        PERFORM pg_advisory_xact_lock(hashtext('product_role_use'));
        IF EXISTS (SELECT 1 FROM product_access_policy WHERE subuser_role_id = NEW.discord_role_id) THEN
            RAISE EXCEPTION 'role_in_use: role % is a subuser role', NEW.discord_role_id USING ERRCODE = 'integrity_constraint_violation';
        END IF;
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER products_role_unshared
    BEFORE INSERT OR UPDATE OF discord_role_id ON products
    FOR EACH ROW EXECUTE FUNCTION products_role_guard();
