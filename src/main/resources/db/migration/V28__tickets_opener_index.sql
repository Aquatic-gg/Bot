-- The staff ticket search by opener reads one member's tickets newest first in any state; tickets_open_by_opener is partial to
-- PENDING and OPEN, so closed tickets, which are never deleted, need an index of their own in id order.
CREATE INDEX tickets_opener_newest ON tickets (opener_subject, id);
