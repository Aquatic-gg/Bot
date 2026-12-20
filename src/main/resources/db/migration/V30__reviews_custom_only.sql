-- The reviews table holds staff-entered reviews of custom products only. The marketplace rows the poll once stored are deleted
-- (irreversible: the way back is a backup taken before this migration), and every column, constraint and index that only
-- they or the catalog used goes. The audit_log rows of deleted reviews stay: audit_log.target_id has no foreign key.

-- (0) what the dropped rows decided must survive them. A feed entry REMOVED, PENDING or FAILED for a review staff hid or deleted
-- would be posted again once the planner no longer consults the reviews table (it retries FAILED and recovers PENDING);
-- HIDDEN is its "never post again" state. A POSTED entry keeps its message and is never posted a second time.
UPDATE review_feed_entries f
SET state = 'HIDDEN', updated_at = now()
FROM reviews r
WHERE r.origin = 'MARKETPLACE' AND r.state IN ('HIDDEN', 'DELETED')
  AND f.marketplace = r.marketplace AND f.review_ref = r.review_ref AND f.state IN ('REMOVED', 'PENDING', 'FAILED');

-- An imported review of an archived product was never public; without product_id nothing would keep it so. Staff can restore it.
UPDATE reviews r
SET state = 'HIDDEN', moderated_at = now(), moderation_reason = 'product archived before V30'
FROM products p
WHERE r.product_id = p.id AND p.status = 'ARCHIVED' AND r.origin = 'IMPORTED' AND r.state = 'VISIBLE';

-- (a) the marketplace rows; they have no import_hash, so this must precede SET NOT NULL
DELETE FROM reviews WHERE origin = 'MARKETPLACE';

-- (b) a live imported review that carried a product or a link was hashed with those two slots filled; the hash now has them
-- empty, so a repeat upload would duplicate it. Recompute with ImportHash's layout: author, text, product, rating, date, link
-- joined by U+001F, the date as Instant.toString of the micros-truncated instant. A row is left on its old hash when another
-- row would hold the new one (the unique key must not fail the migration). Tombstones have no content to rehash.
WITH candidate AS (
    SELECT id,
           encode(sha256(convert_to(
               coalesce(author_name, '') || chr(31) || body || chr(31) || '' || chr(31) || coalesce(rating::text, '') || chr(31) ||
               CASE
                   WHEN reviewed_at IS NULL THEN ''
                   ELSE to_char(reviewed_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS') ||
                        CASE
                            WHEN extract(microseconds FROM reviewed_at AT TIME ZONE 'UTC')::bigint % 1000000 = 0 THEN ''
                            WHEN extract(microseconds FROM reviewed_at AT TIME ZONE 'UTC')::bigint % 1000 = 0 THEN
                                '.' || lpad(((extract(microseconds FROM reviewed_at AT TIME ZONE 'UTC')::bigint % 1000000) / 1000)::text, 3, '0')
                            ELSE '.' || lpad((extract(microseconds FROM reviewed_at AT TIME ZONE 'UTC')::bigint % 1000000)::text, 6, '0')
                        END || 'Z'
               END || chr(31) || '',
               'UTF8')), 'hex') AS new_hash
    FROM reviews
    WHERE origin = 'IMPORTED' AND state <> 'DELETED' AND body IS NOT NULL AND (product_id IS NOT NULL OR source_url IS NOT NULL)
),
ranked AS (
    SELECT id, new_hash, row_number() OVER (PARTITION BY new_hash ORDER BY id) AS position
    FROM candidate
)
UPDATE reviews
SET import_hash = ranked.new_hash
FROM ranked
WHERE reviews.id = ranked.id
  AND ranked.position = 1
  AND NOT EXISTS (SELECT 1 FROM reviews other WHERE other.import_hash = ranked.new_hash AND other.id <> reviews.id);

-- (c) what names a removed column; dropping the column would silently drop a CHECK, so the two that must stay are re-added in (f)
ALTER TABLE reviews
    DROP CONSTRAINT reviews_origin_shape,
    DROP CONSTRAINT reviews_origin,
    DROP CONSTRAINT reviews_marketplace,
    DROP CONSTRAINT reviews_marketplace_ref,
    DROP CONSTRAINT reviews_imported_has_body,
    DROP CONSTRAINT reviews_deleted_keeps_nothing;
DROP INDEX reviews_product_state_sort;

-- (d)
ALTER TABLE reviews
    DROP COLUMN origin,
    DROP COLUMN marketplace,
    DROP COLUMN review_ref,
    DROP COLUMN listing_ref,
    DROP COLUMN product_id,
    DROP COLUMN source_url,
    DROP COLUMN verified_buyer,
    DROP COLUMN delisted_at;

-- (e)
ALTER TABLE reviews ALTER COLUMN import_hash SET NOT NULL;

-- (f) a deleted review is a bare tombstone; every other review has its text
ALTER TABLE reviews
    ADD CONSTRAINT reviews_deleted_keeps_nothing CHECK (
        state <> 'DELETED' OR (body IS NULL AND author_name IS NULL AND rating IS NULL)
    ),
    ADD CONSTRAINT reviews_has_body CHECK (state = 'DELETED' OR body IS NOT NULL);
