ALTER TABLE verification_reviews
    ADD COLUMN reminder_attempted_at TIMESTAMPTZ,
    DROP CONSTRAINT verification_reviews_status,
    ADD CONSTRAINT verification_reviews_status CHECK (status IN ('PENDING', 'APPROVED', 'DENIED', 'DISCARDED', 'EXPIRED'));

CREATE INDEX verification_reviews_pending_age ON verification_reviews (created_at, id)
    WHERE status = 'PENDING';
