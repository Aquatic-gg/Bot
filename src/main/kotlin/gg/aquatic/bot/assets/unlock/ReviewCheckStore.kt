package gg.aquatic.bot.assets.unlock

import gg.aquatic.bot.assets.grant.AssetGrant
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.product.Marketplace
import org.jetbrains.exposed.v1.core.LongColumnType
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.VarCharColumnType
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.javatime.JavaOffsetDateTimeColumnType
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.time.Instant
import java.time.ZoneOffset

/**
 * The last check per member, product and marketplace. Only time and outcome are kept, never what the marketplace answered.
 * A check is not audited: it changes no access, and the grant it may produce is.
 */
class ReviewCheckStore(private val database: Database) {
    /**
     * Keeps [outcome] as the last check of the key unless a newer one is stored. A refreshed row takes a new id, so id order is
     * recency order.
     */
    suspend fun record(memberDiscordId: Long, productId: Long, marketplace: Marketplace, outcome: ReviewCheckOutcome, at: Instant) {
        database.transaction {
            // Exposed mutates nullability on raw SQL parameters, so each call gets fresh column types.
            exec(
                """
                INSERT INTO asset_review_checks (member_discord_id, product_id, marketplace, outcome, checked_at)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (member_discord_id, product_id, marketplace) DO UPDATE SET
                    id = nextval(pg_get_serial_sequence('asset_review_checks', 'id')),
                    outcome = EXCLUDED.outcome,
                    checked_at = EXCLUDED.checked_at
                WHERE asset_review_checks.checked_at <= EXCLUDED.checked_at
                """.trimIndent(),
                listOf(
                    LongColumnType() to memberDiscordId,
                    LongColumnType() to productId,
                    VarCharColumnType(16) to marketplace.name,
                    VarCharColumnType(24) to outcome.name,
                    JavaOffsetDateTimeColumnType() to at.atOffset(ZoneOffset.UTC),
                ),
            )
        }
    }

    /**
     * The check shown beside each grant, by grant id: of the grant's own marketplace for a review grant, the newest of the
     * member's checks for the product for a staff grant. Grants without a check are absent.
     */
    suspend fun latestFor(grants: List<AssetGrant>): Map<Long, ReviewCheck> {
        if (grants.isEmpty()) return emptyMap()
        val members = grants.map { it.memberDiscordId }.distinct()
        val products = grants.map { it.productId }.distinct()
        val checks = database.transaction {
            ReviewCheckTable.selectAll()
                .where { (ReviewCheckTable.memberDiscordId inList members) and (ReviewCheckTable.productId inList products) }
                .map { it.toCheck() }
        }
        val byPair = checks.groupBy { it.memberDiscordId to it.productId }
        return buildMap {
            for (grant in grants) {
                val pair = byPair[grant.memberDiscordId to grant.productId] ?: continue
                val check = when (val marketplace = grant.marketplace) {
                    null -> pair.maxByOrNull { it.checkedAt }
                    else -> pair.firstOrNull { it.marketplace == marketplace }
                }
                if (check != null) put(grant.id, check)
            }
        }
    }

    /** Newest check first; the cursor is the id of the last row of the previous page, which [search] returns paired with its check. */
    suspend fun search(filter: ReviewCheckFilter): List<Pair<Long, ReviewCheck>> = database.transaction {
        ReviewCheckTable.selectAll()
            .where {
                (filter.memberDiscordId?.let { ReviewCheckTable.memberDiscordId eq it } ?: Op.TRUE) and
                    (filter.productId?.let { ReviewCheckTable.productId eq it } ?: Op.TRUE) and
                    (filter.before?.let { ReviewCheckTable.id less it } ?: Op.TRUE)
            }
            .orderBy(ReviewCheckTable.id, SortOrder.DESC)
            .limit(filter.limit)
            .map { it[ReviewCheckTable.id] to it.toCheck() }
    }

    private fun ResultRow.toCheck() = ReviewCheck(
        memberDiscordId = this[ReviewCheckTable.memberDiscordId],
        productId = this[ReviewCheckTable.productId],
        marketplace = Marketplace.valueOf(this[ReviewCheckTable.marketplace]),
        outcome = ReviewCheckOutcome.valueOf(this[ReviewCheckTable.outcome]),
        checkedAt = this[ReviewCheckTable.checkedAt].toInstant(),
    )
}
