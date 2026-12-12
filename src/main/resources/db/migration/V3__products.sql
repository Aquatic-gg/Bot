-- Products the bot knows about and where each is sold. Archiving is a status, rows are never deleted.
CREATE TABLE products (
    id                 BIGSERIAL PRIMARY KEY,
    slug               VARCHAR(32)  NOT NULL,
    name               VARCHAR(100) NOT NULL,
    discord_role_id    BIGINT,
    ticket_category_id BIGINT,
    version_source     VARCHAR(300),
    supported_versions VARCHAR(100),
    status             VARCHAR(16)  NOT NULL,
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at         TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT products_slug_unique UNIQUE (slug),
    CONSTRAINT products_status CHECK (status IN ('ACTIVE', 'ARCHIVED'))
);

CREATE UNIQUE INDEX products_role_unique ON products (discord_role_id) WHERE discord_role_id IS NOT NULL;

CREATE TABLE product_listings (
    product_id  BIGINT       NOT NULL CONSTRAINT fk_product_listings_product_id__id REFERENCES products (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    marketplace VARCHAR(20)  NOT NULL,
    url         VARCHAR(300) NOT NULL,
    price_minor INTEGER      NOT NULL,
    currency    CHAR(3)      NOT NULL,
    CONSTRAINT pk_product_listings PRIMARY KEY (product_id, marketplace),
    CONSTRAINT product_listings_price CHECK (price_minor BETWEEN 0 AND 1000000),
    CONSTRAINT product_listings_marketplace CHECK (marketplace IN ('BUILTBYBIT', 'SPIGOTMC', 'POLYMART')),
    CONSTRAINT product_listings_currency CHECK (currency IN ('USD', 'EUR'))
);
