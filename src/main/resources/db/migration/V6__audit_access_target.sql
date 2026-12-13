-- Panel access events (login, logout, denied) are not about a product, a license or a person's data: they get their own target kind.
ALTER TABLE audit_log DROP CONSTRAINT audit_log_target_kind;
ALTER TABLE audit_log ADD CONSTRAINT audit_log_target_kind CHECK (target_kind IN ('PRODUCT', 'LICENSE', 'USER', 'ACCESS'));
