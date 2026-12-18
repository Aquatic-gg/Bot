-- The staff ticket queue pages by id newest first within a state; a product, category or claimer filter on closed tickets
-- (never deleted, so the bulk of the table) would otherwise walk every closed id to find a sparse match.
CREATE INDEX tickets_status_product ON tickets (status, product_id, id);
CREATE INDEX tickets_status_claimer ON tickets (status, claimed_by_subject, id);
