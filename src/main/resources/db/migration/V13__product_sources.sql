-- Where a product's live numbers come from (bStats plugin id, GitHub repository) and the role members opt in to for its
-- release pings. The GitHub repository is stored lower-case, GitHub treats it case-insensitively.
ALTER TABLE products
    ADD COLUMN bstats_plugin_id INTEGER,
    ADD COLUMN github_repo      VARCHAR(100),
    ADD COLUMN ping_role_id     BIGINT,
    ADD CONSTRAINT products_bstats_plugin_id CHECK (bstats_plugin_id BETWEEN 1 AND 9999999),
    ADD CONSTRAINT products_github_repo CHECK (github_repo = lower(github_repo) AND github_repo ~ '^[a-z0-9._-]+/[a-z0-9._-]+$'),
    ADD CONSTRAINT products_ping_role_distinct CHECK (ping_role_id IS NULL OR ping_role_id IS DISTINCT FROM discord_role_id);

CREATE UNIQUE INDEX products_github_repo_unique ON products (github_repo) WHERE github_repo IS NOT NULL;
CREATE UNIQUE INDEX products_ping_role_unique ON products (ping_role_id) WHERE ping_role_id IS NOT NULL;

-- A ping role is a role members choose to hold; the reconciler grants and takes product, subuser and retired roles by
-- licence, so one role may never be both. The advisory lock is the one the V9 guards take, it serialises every pair.
CREATE OR REPLACE FUNCTION product_access_policy_role_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.subuser_role_id IS NOT NULL THEN
        PERFORM pg_advisory_xact_lock(hashtext('product_role_use'));
        IF EXISTS (SELECT 1 FROM products WHERE discord_role_id = NEW.subuser_role_id) THEN
            RAISE EXCEPTION 'role_in_use: role % is a product role', NEW.subuser_role_id USING ERRCODE = 'integrity_constraint_violation';
        END IF;
        IF EXISTS (SELECT 1 FROM products WHERE ping_role_id = NEW.subuser_role_id) THEN
            RAISE EXCEPTION 'role_in_use: role % is a ping role', NEW.subuser_role_id USING ERRCODE = 'integrity_constraint_violation';
        END IF;
    END IF;
    RETURN NEW;
END;
$$;

CREATE OR REPLACE FUNCTION products_role_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.discord_role_id IS NOT NULL THEN
        PERFORM pg_advisory_xact_lock(hashtext('product_role_use'));
        IF EXISTS (SELECT 1 FROM product_access_policy WHERE subuser_role_id = NEW.discord_role_id) THEN
            RAISE EXCEPTION 'role_in_use: role % is a subuser role', NEW.discord_role_id USING ERRCODE = 'integrity_constraint_violation';
        END IF;
        IF EXISTS (SELECT 1 FROM products WHERE ping_role_id = NEW.discord_role_id AND id IS DISTINCT FROM NEW.id) THEN
            RAISE EXCEPTION 'role_in_use: role % is a ping role', NEW.discord_role_id USING ERRCODE = 'integrity_constraint_violation';
        END IF;
    END IF;
    RETURN NEW;
END;
$$;

CREATE FUNCTION products_ping_role_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.ping_role_id IS NOT NULL THEN
        PERFORM pg_advisory_xact_lock(hashtext('product_role_use'));
        IF EXISTS (SELECT 1 FROM products WHERE discord_role_id = NEW.ping_role_id AND id IS DISTINCT FROM NEW.id) THEN
            RAISE EXCEPTION 'role_in_use: role % is a product role', NEW.ping_role_id USING ERRCODE = 'integrity_constraint_violation';
        END IF;
        IF EXISTS (SELECT 1 FROM product_access_policy WHERE subuser_role_id = NEW.ping_role_id) THEN
            RAISE EXCEPTION 'role_in_use: role % is a subuser role', NEW.ping_role_id USING ERRCODE = 'integrity_constraint_violation';
        END IF;
        IF EXISTS (SELECT 1 FROM retired_product_roles WHERE role_id = NEW.ping_role_id) THEN
            RAISE EXCEPTION 'role_in_use: role % is a retired product role', NEW.ping_role_id USING ERRCODE = 'integrity_constraint_violation';
        END IF;
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER products_ping_role_unshared
    BEFORE INSERT OR UPDATE OF ping_role_id ON products
    FOR EACH ROW EXECUTE FUNCTION products_ping_role_guard();

-- The last good value of each source group per product. A failed fetch writes only its failed_at and error, so the
-- previous numbers stay; the three groups (marketplace, bStats, release) never overwrite one another.
CREATE TABLE product_stats (
    product_id         BIGINT       NOT NULL CONSTRAINT fk_product_stats_product_id__id REFERENCES products (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    source_ref         VARCHAR(200),
    version            VARCHAR(64),
    mc_versions        VARCHAR(512),
    rating             NUMERIC(3, 2),
    reviews            INTEGER,
    version_changed_at TIMESTAMPTZ,
    market_fetched_at  TIMESTAMPTZ,
    market_failed_at   TIMESTAMPTZ,
    market_error       VARCHAR(64),
    bstats_plugin_id   INTEGER,
    servers            INTEGER,
    players            INTEGER,
    bstats_fetched_at  TIMESTAMPTZ,
    bstats_failed_at   TIMESTAMPTZ,
    bstats_error       VARCHAR(64),
    release_version    VARCHAR(100),
    release_at         TIMESTAMPTZ,
    CONSTRAINT pk_product_stats PRIMARY KEY (product_id),
    CONSTRAINT product_stats_rating CHECK (rating BETWEEN 0 AND 5),
    CONSTRAINT product_stats_counts CHECK (
        COALESCE(reviews, 0) BETWEEN 0 AND 1000000000
        AND COALESCE(servers, 0) BETWEEN 0 AND 1000000000
        AND COALESCE(players, 0) BETWEEN 0 AND 1000000000
    )
);
