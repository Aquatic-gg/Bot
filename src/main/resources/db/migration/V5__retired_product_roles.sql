-- Roles a product has given up. The bot keeps managing them until it has taken them from everyone who still holds them,
-- so a move that failed or never ran is finished by the next full pass.
CREATE TABLE retired_product_roles (
    role_id    BIGINT      NOT NULL,
    retired_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_retired_product_roles PRIMARY KEY (role_id)
);
