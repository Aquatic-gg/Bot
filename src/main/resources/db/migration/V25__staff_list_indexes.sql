-- The staff lists page by id (newest) or by expiry, with a state filter that is often sparse. Each state gets a partial index
-- in id order, so a page reads entries of its own state only; the expiry order is walked on licenses_expiry_order (licenses_expiry
-- is partial to ACTIVE and dated, and has no id), and the few suspended or closed licenses are sorted from their id index.
CREATE INDEX licenses_expiry_order ON licenses (expires_at, id);
CREATE INDEX licenses_live_newest ON licenses (id) WHERE status = 'ACTIVE' AND staff_suspended = FALSE;
CREATE INDEX licenses_suspended_newest ON licenses (id) WHERE status = 'ACTIVE' AND staff_suspended = TRUE;
CREATE INDEX licenses_dated_newest ON licenses (id) WHERE status = 'ACTIVE' AND staff_suspended = FALSE AND expires_at IS NOT NULL;
CREATE INDEX licenses_closed_newest ON licenses (id) WHERE status <> 'ACTIVE';

-- The open grant and active punishment lists page newest first over the few rows that are still open.
CREATE INDEX subuser_grants_open_newest ON subuser_grants (id) WHERE status <> 'ENDED';
CREATE INDEX punishments_open_newest ON punishments (id) WHERE ended_at IS NULL;
