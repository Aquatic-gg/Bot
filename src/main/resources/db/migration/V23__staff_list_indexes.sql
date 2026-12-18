-- The staff license list pages by expiry over every license; licenses_expiry is partial (ACTIVE, dated) and cannot serve that order.
CREATE INDEX licenses_expiry_order ON licenses (expires_at, id);
