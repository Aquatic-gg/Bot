-- Who holds which product. The holder is a Discord user id; erasing a person (later) clears it here, never in the audit log.
CREATE TABLE licenses (
    id                BIGSERIAL PRIMARY KEY,
    product_id        BIGINT      NOT NULL CONSTRAINT fk_licenses_product_id__id REFERENCES products (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    holder_discord_id BIGINT      NOT NULL,
    source            VARCHAR(20) NOT NULL,
    status            VARCHAR(16) NOT NULL,
    expires_at        TIMESTAMPTZ,
    staff_suspended   BOOLEAN     NOT NULL DEFAULT FALSE,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT licenses_source CHECK (source IN ('MANUAL', 'BUILTBYBIT', 'SPIGOTMC', 'POLYMART')),
    CONSTRAINT licenses_status CHECK (status IN ('ACTIVE', 'REVOKED', 'REFUNDED'))
);

CREATE INDEX licenses_holder ON licenses (holder_discord_id);
CREATE INDEX licenses_product ON licenses (product_id);

-- Second guard behind ProductService: a slug identifies a product to everyone who holds a license, so it stays once one exists.
CREATE FUNCTION products_slug_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.slug IS DISTINCT FROM OLD.slug AND EXISTS (SELECT 1 FROM licenses WHERE product_id = OLD.id) THEN
        RAISE EXCEPTION 'slug_locked: product % has licenses', OLD.id USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER products_slug_locked
    BEFORE UPDATE OF slug ON products
    FOR EACH ROW EXECUTE FUNCTION products_slug_guard();
