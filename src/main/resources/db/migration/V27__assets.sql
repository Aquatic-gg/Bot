CREATE TABLE assets (
    id                 BIGSERIAL PRIMARY KEY,
    product_id         BIGINT        NOT NULL CONSTRAINT fk_assets_product_id__id REFERENCES products (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    title              VARCHAR(100)  NOT NULL,
    description        VARCHAR(1000) NOT NULL DEFAULT '',
    version            VARCHAR(64)   NOT NULL DEFAULT '',
    kind               VARCHAR(16)   NOT NULL,
    access             VARCHAR(16)   NOT NULL,
    unlock_marketplace VARCHAR(16),
    object_key         VARCHAR(200),
    file_name          VARCHAR(128),
    size_bytes         BIGINT,
    sha256             CHAR(64),
    download_count     BIGINT        NOT NULL DEFAULT 0,
    archived_at        TIMESTAMPTZ,
    created_at         TIMESTAMPTZ   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at         TIMESTAMPTZ   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT assets_kind CHECK (kind IN ('CONFIG', 'SCHEMATIC', 'RESOURCE_PACK', 'MODEL', 'OTHER')),
    CONSTRAINT assets_access CHECK (access IN ('OPEN', 'REVIEW_LOCKED')),
    CONSTRAINT assets_unlock_marketplace CHECK (unlock_marketplace IN ('BUILTBYBIT', 'SPIGOTMC', 'POLYMART')),
    CONSTRAINT assets_lock_names_marketplace CHECK ((access = 'REVIEW_LOCKED') = (unlock_marketplace IS NOT NULL)),
    CONSTRAINT assets_file_all_or_none CHECK (
        (object_key IS NULL AND file_name IS NULL AND size_bytes IS NULL AND sha256 IS NULL)
        OR (object_key IS NOT NULL AND file_name IS NOT NULL AND size_bytes IS NOT NULL AND sha256 IS NOT NULL)
    )
);

CREATE INDEX assets_product_archived ON assets (product_id, archived_at);

CREATE TABLE asset_uploads (
    id            BIGSERIAL PRIMARY KEY,
    asset_id      BIGINT       NOT NULL CONSTRAINT fk_asset_uploads_asset_id__id REFERENCES assets (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    object_key    VARCHAR(200) NOT NULL UNIQUE,
    file_name     VARCHAR(128) NOT NULL,
    size_bytes    BIGINT       NOT NULL,
    sha256        CHAR(64)     NOT NULL,
    content_type  VARCHAR(100) NOT NULL,
    state         VARCHAR(16)  NOT NULL,
    expires_at    TIMESTAMPTZ  NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    superseded_at TIMESTAMPTZ,
    CONSTRAINT asset_uploads_state CHECK (state IN ('PENDING', 'DONE', 'SUPERSEDED', 'FAILED'))
);

CREATE INDEX asset_uploads_asset ON asset_uploads (asset_id);
CREATE INDEX asset_uploads_state_expires ON asset_uploads (state, expires_at);

-- Holds who unlocked what and why, never a review, its text, its rating or a marketplace buyer reference.
CREATE TABLE asset_unlock_grants (
    id                BIGSERIAL PRIMARY KEY,
    member_discord_id BIGINT       NOT NULL,
    product_id        BIGINT       NOT NULL CONSTRAINT fk_asset_unlock_grants_product_id__id REFERENCES products (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    asset_id          BIGINT       CONSTRAINT fk_asset_unlock_grants_asset_id__id REFERENCES assets (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    source            VARCHAR(24)  NOT NULL,
    marketplace       VARCHAR(16),
    granted_at        TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    granted_by        BIGINT       CONSTRAINT fk_asset_unlock_grants_granted_by__id REFERENCES subjects (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    reason            VARCHAR(500),
    revoked_at        TIMESTAMPTZ,
    revoked_by        BIGINT       CONSTRAINT fk_asset_unlock_grants_revoked_by__id REFERENCES subjects (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    revoke_reason     VARCHAR(500),
    CONSTRAINT asset_unlock_grants_source CHECK (source IN ('MARKETPLACE_REVIEW', 'STAFF')),
    CONSTRAINT asset_unlock_grants_marketplace CHECK (marketplace IN ('BUILTBYBIT', 'SPIGOTMC', 'POLYMART'))
);

-- One live grant per member, scope and marketplace; asset_id NULL (the whole product) is folded to 0 and a NULL marketplace (staff) to '' so they take part in the uniqueness.
CREATE UNIQUE INDEX asset_unlock_grants_live
    ON asset_unlock_grants (member_discord_id, product_id, COALESCE(asset_id, 0), COALESCE(marketplace, ''))
    WHERE revoked_at IS NULL;
CREATE INDEX asset_unlock_grants_product ON asset_unlock_grants (product_id, asset_id);

CREATE TABLE asset_downloads (
    id                UUID PRIMARY KEY,
    asset_id          BIGINT      NOT NULL CONSTRAINT fk_asset_downloads_asset_id__id REFERENCES assets (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    member_discord_id BIGINT      NOT NULL,
    minted_at         TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at        TIMESTAMPTZ NOT NULL
);

CREATE INDEX asset_downloads_member ON asset_downloads (member_discord_id);
CREATE INDEX asset_downloads_minted ON asset_downloads (minted_at);

ALTER TABLE audit_log DROP CONSTRAINT audit_log_target_kind;
ALTER TABLE audit_log ADD CONSTRAINT audit_log_target_kind CHECK (target_kind IN ('PRODUCT', 'LICENSE', 'USER', 'ACCESS', 'REVIEW', 'ASSET'));
