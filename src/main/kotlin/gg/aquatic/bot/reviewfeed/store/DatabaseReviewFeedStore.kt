package gg.aquatic.bot.reviewfeed.store

import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.product.Marketplace
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.javatime.CurrentTimestampWithTimeZone
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

/** [ReviewFeedStore] in review_feed_entries and review_feed_sources; the primary key makes a claim a single atomic insert. */
class DatabaseReviewFeedStore(private val database: Database) : ReviewFeedStore {
    override suspend fun entriesOf(marketplace: Marketplace, listing: ListingRef): List<FeedEntry> = database.transaction {
        ReviewFeedTable.selectAll()
            .where { (ReviewFeedTable.marketplace eq marketplace.name) and (ReviewFeedTable.listingRef eq listing.externalId) }
            .map { it.toEntry() }
    }

    override suspend fun isSeeded(marketplace: Marketplace, listing: ListingRef): Boolean = database.transaction {
        !ReviewSourceTable.selectAll()
            .where { (ReviewSourceTable.marketplace eq marketplace.name) and (ReviewSourceTable.listingRef eq listing.externalId) }
            .empty()
    }

    override suspend fun seed(marketplace: Marketplace, listing: ListingRef, reviewRefs: Collection<String>) {
        database.transaction {
            ReviewSourceTable.insertIgnore {
                it[ReviewSourceTable.marketplace] = marketplace.name
                it[listingRef] = listing.externalId
            }
            if (reviewRefs.isNotEmpty()) {
                ReviewFeedTable.batchInsert(reviewRefs.distinct(), ignore = true) { ref ->
                    this[ReviewFeedTable.marketplace] = marketplace.name
                    this[ReviewFeedTable.reviewRef] = ref
                    this[ReviewFeedTable.listingRef] = listing.externalId
                    this[ReviewFeedTable.productId] = listing.productId
                    this[ReviewFeedTable.state] = FeedState.SEEDED.name
                }
            }
        }
    }

    override suspend fun claim(marketplace: Marketplace, listing: ListingRef, reviewRef: String): Boolean = database.transaction {
        val inserted = ReviewFeedTable.insertIgnore {
            it[ReviewFeedTable.marketplace] = marketplace.name
            it[ReviewFeedTable.reviewRef] = reviewRef
            it[listingRef] = listing.externalId
            it[productId] = listing.productId
            it[state] = FeedState.PENDING.name
        }.insertedCount > 0
        inserted || ReviewFeedTable.update({ key(marketplace, reviewRef) and (ReviewFeedTable.state eq FeedState.REMOVED.name) }) {
            it[state] = FeedState.PENDING.name
            it[channelId] = null
            it[messageId] = null
            it[contentHash] = null
            it[misses] = ZERO
            it[attempts] = ZERO
            it[updatedAt] = CurrentTimestampWithTimeZone
        } > 0
    }

    override suspend fun retryFailed(entry: FeedEntry): Boolean = database.transaction {
        ReviewFeedTable.update({
            key(entry.marketplace, entry.reviewRef) and
                (ReviewFeedTable.state eq FeedState.FAILED.name) and (ReviewFeedTable.updatedAt eq entry.updatedAt)
        }) {
            it[state] = FeedState.PENDING.name
            it[attempts] = ZERO
            it[misses] = ZERO
            it[updatedAt] = CurrentTimestampWithTimeZone
        } > 0
    }

    override suspend fun markPosted(marketplace: Marketplace, reviewRef: String, channelId: Long, messageId: Long, contentHash: String): Boolean =
        database.transaction {
            ReviewFeedTable.update({ key(marketplace, reviewRef) and (ReviewFeedTable.state eq FeedState.PENDING.name) }) {
                it[state] = FeedState.POSTED.name
                it[ReviewFeedTable.channelId] = channelId
                it[ReviewFeedTable.messageId] = messageId
                it[ReviewFeedTable.contentHash] = contentHash
                it[attempts] = ZERO
                it[misses] = ZERO
                it[updatedAt] = CurrentTimestampWithTimeZone
            } > 0
        }

    override suspend fun markEdited(marketplace: Marketplace, reviewRef: String, contentHash: String) {
        database.transaction {
            ReviewFeedTable.update({ key(marketplace, reviewRef) and (ReviewFeedTable.state eq FeedState.POSTED.name) }) {
                it[ReviewFeedTable.contentHash] = contentHash
                it[updatedAt] = CurrentTimestampWithTimeZone
            }
        }
    }

    override suspend fun setState(marketplace: Marketplace, reviewRef: String, from: Set<FeedState>, to: FeedState): Boolean =
        database.transaction {
            ReviewFeedTable.update({ key(marketplace, reviewRef) and (ReviewFeedTable.state inList from.map { it.name }) }) {
                it[state] = to.name
                it[updatedAt] = CurrentTimestampWithTimeZone
            } > 0
        }

    override suspend fun recordMiss(marketplace: Marketplace, reviewRef: String): Int = database.transaction {
        ReviewFeedTable.update({ key(marketplace, reviewRef) and (ReviewFeedTable.misses less MAX_COUNT) }) {
            it[misses] = misses + 1.toShort()
            it[updatedAt] = CurrentTimestampWithTimeZone
        }
        ReviewFeedTable.selectAll().where { key(marketplace, reviewRef) }.singleOrNull()?.get(ReviewFeedTable.misses)?.toInt() ?: 0
    }

    override suspend fun clearMisses(marketplace: Marketplace, reviewRef: String) {
        database.transaction {
            ReviewFeedTable.update({ key(marketplace, reviewRef) and (ReviewFeedTable.misses greater ZERO) }) {
                it[misses] = ZERO
                it[updatedAt] = CurrentTimestampWithTimeZone
            }
        }
    }

    override suspend fun recordFailure(marketplace: Marketplace, reviewRef: String): Int = database.transaction {
        ReviewFeedTable.update({ key(marketplace, reviewRef) and (ReviewFeedTable.attempts less MAX_COUNT) }) {
            it[attempts] = attempts + 1.toShort()
            it[updatedAt] = CurrentTimestampWithTimeZone
        }
        ReviewFeedTable.selectAll().where { key(marketplace, reviewRef) }.singleOrNull()?.get(ReviewFeedTable.attempts)?.toInt() ?: 0
    }

    private fun key(marketplace: Marketplace, reviewRef: String): Op<Boolean> =
        (ReviewFeedTable.marketplace eq marketplace.name) and (ReviewFeedTable.reviewRef eq reviewRef)

    private fun ResultRow.toEntry() = FeedEntry(
        marketplace = Marketplace.valueOf(this[ReviewFeedTable.marketplace]),
        reviewRef = this[ReviewFeedTable.reviewRef],
        listingRef = this[ReviewFeedTable.listingRef],
        productId = this[ReviewFeedTable.productId],
        state = FeedState.valueOf(this[ReviewFeedTable.state]),
        channelId = this[ReviewFeedTable.channelId],
        messageId = this[ReviewFeedTable.messageId],
        contentHash = this[ReviewFeedTable.contentHash],
        misses = this[ReviewFeedTable.misses].toInt(),
        attempts = this[ReviewFeedTable.attempts].toInt(),
        updatedAt = this[ReviewFeedTable.updatedAt],
    )

    private companion object {
        const val MAX_COUNT: Short = 10
        const val ZERO: Short = 0
    }
}
