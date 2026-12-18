package gg.aquatic.bot.reviews.store

import gg.aquatic.bot.audit.AuditScope
import gg.aquatic.bot.audit.SubjectTable
import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.product.ProductTable
import gg.aquatic.bot.reviews.ImportedReview
import gg.aquatic.bot.reviews.ModerationMark
import gg.aquatic.bot.reviews.RecordOutcome
import gg.aquatic.bot.reviews.Review
import gg.aquatic.bot.reviews.ReviewAggregate
import gg.aquatic.bot.reviews.ReviewFilter
import gg.aquatic.bot.reviews.ReviewOrigin
import gg.aquatic.bot.reviews.ReviewPage
import gg.aquatic.bot.reviews.ReviewProduct
import gg.aquatic.bot.reviews.ReviewRecord
import gg.aquatic.bot.reviews.ReviewState
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.javatime.CurrentTimestampWithTimeZone
import org.jetbrains.exposed.v1.jdbc.Query
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/** [ReviewStore] in the reviews table; the unique keys make an insert of a known review a no-op. */
class DatabaseReviewStore(private val database: Database) : ReviewStore {
    override suspend fun record(marketplace: Marketplace, listing: ListingRef, reviews: List<ReviewRecord>): RecordOutcome =
        database.transaction {
            val incoming = reviews.distinctBy { it.reviewRef }
            val storedRefs = ReviewTable.select(ReviewTable.reviewRef)
                .where { listingOf(marketplace, listing) and (ReviewTable.state neq ReviewState.DELETED.name) }
                .mapNotNull { it[ReviewTable.reviewRef] }
                .toSet()
            val known = incoming.map { it.reviewRef }.chunked(IN_LIST_CHUNK).flatMap { refs ->
                ReviewTable.selectAll()
                    .where { (ReviewTable.marketplace eq marketplace.name) and (ReviewTable.reviewRef inList refs) }
                    .toList()
            }.associateBy { checkNotNull(it[ReviewTable.reviewRef]) }

            var created = 0
            var updated = 0
            for (review in incoming) {
                val row = known[review.reviewRef]
                when {
                    row == null -> if (insert(marketplace, listing, review)) created++
                    row[ReviewTable.state] == ReviewState.DELETED.name -> Unit
                    differs(row, listing, review) -> {
                        refill(row[ReviewTable.id], listing, review)
                        updated++
                    }
                }
            }

            val present = incoming.mapTo(HashSet()) { it.reviewRef }
            val canary = storedRefs.size >= CANARY_MIN_STORED && storedRefs.none { it in present }
            val missing = if (canary) emptyList() else storedRefs.filter { it !in present }
            var delisted = 0
            for (refs in missing.chunked(IN_LIST_CHUNK)) {
                delisted += ReviewTable.update({
                    (ReviewTable.marketplace eq marketplace.name) and (ReviewTable.reviewRef inList refs) and ReviewTable.delistedAt.isNull()
                }) {
                    it[delistedAt] = OffsetDateTime.now(ZoneOffset.UTC)
                    it[updatedAt] = CurrentTimestampWithTimeZone
                }
            }
            RecordOutcome(created, updated, delisted, canary)
        }

    override suspend fun suppressed(marketplace: Marketplace, listing: ListingRef): Set<String> = database.transaction {
        ReviewTable.select(ReviewTable.reviewRef)
            .where {
                listingOf(marketplace, listing) and
                    (ReviewTable.state inList listOf(ReviewState.HIDDEN.name, ReviewState.DELETED.name))
            }
            .mapNotNull { it[ReviewTable.reviewRef] }
            .toSet()
    }

    override suspend fun namesMissing(marketplace: Marketplace, listing: ListingRef, limit: Int): List<String> = database.transaction {
        ReviewTable.select(ReviewTable.reviewRef)
            .where {
                listingOf(marketplace, listing) and ReviewTable.authorName.isNull() and ReviewTable.body.isNotNull() and
                    (ReviewTable.state neq ReviewState.DELETED.name)
            }
            .orderBy(ReviewTable.id, SortOrder.ASC)
            .limit(limit)
            .mapNotNull { it[ReviewTable.reviewRef] }
    }

    override suspend fun setAuthor(marketplace: Marketplace, reviewRef: String, author: String): Boolean = database.transaction {
        ReviewTable.update({
            (ReviewTable.marketplace eq marketplace.name) and (ReviewTable.reviewRef eq reviewRef) and ReviewTable.authorName.isNull() and
                (ReviewTable.state neq ReviewState.DELETED.name)
        }) {
            it[authorName] = author
            it[updatedAt] = CurrentTimestampWithTimeZone
        } > 0
    }

    override suspend fun publicPage(productId: Long?, limit: Int, after: ReviewCursor?): ReviewPage = database.transaction {
        page(joined().selectAll().where { publicScope(productId) and keyset(after) }, limit)
    }

    override suspend fun aggregate(productId: Long?): ReviewAggregate = database.transaction {
        val total = ReviewTable.id.count()
        val counts = joined().select(ReviewTable.rating, total).where { publicScope(productId) }.groupBy(ReviewTable.rating)
            .associate { it[ReviewTable.rating]?.toInt() to it[total].toInt() }
        aggregateOf(counts)
    }

    override suspend fun aggregatesByProduct(): Map<ReviewProduct, ReviewAggregate> = database.transaction {
        val total = ReviewTable.id.count()
        joined().select(ReviewTable.productId, ProductTable.slug, ProductTable.name, ReviewTable.rating, total)
            .where { publicScope(null) and ReviewTable.productId.isNotNull() }
            .groupBy(ReviewTable.productId, ProductTable.slug, ProductTable.name, ReviewTable.rating)
            .groupBy(
                { ReviewProduct(checkNotNull(it[ReviewTable.productId]), it[ProductTable.slug], it[ProductTable.name]) },
                { it[ReviewTable.rating]?.toInt() to it[total].toInt() },
            )
            .mapValues { (_, counts) -> aggregateOf(counts.toMap()) }
    }

    override suspend fun adminPage(filter: ReviewFilter, limit: Int, after: ReviewCursor?): ReviewPage = database.transaction {
        var condition: Op<Boolean> = keyset(after)
        filter.productId?.let { condition = condition and (ReviewTable.productId eq it) }
        filter.rating?.let { condition = condition and (ReviewTable.rating eq it.toShort()) }
        filter.state?.let { condition = condition and (ReviewTable.state eq it.name) }
        filter.origin?.let { condition = condition and (ReviewTable.origin eq it.name) }
        page(joined().selectAll().where { condition }, limit)
    }

    override suspend fun find(id: Long): Review? = database.transaction {
        joined().selectAll().where { ReviewTable.id eq id }.singleOrNull()?.toReview()
    }

    override fun lock(scope: AuditScope, id: Long): Review? = scope.tx.run {
        val row = ReviewTable.selectAll().where { ReviewTable.id eq id }.forUpdate().singleOrNull() ?: return@run null
        val product = row[ReviewTable.productId]?.let { productId ->
            ProductTable.selectAll().where { ProductTable.id eq productId }.single()
                .let { ReviewProduct(productId, it[ProductTable.slug], it[ProductTable.name]) }
        }
        val userId = row[ReviewTable.moderatedBy]?.let { subject ->
            SubjectTable.selectAll().where { SubjectTable.id eq subject }.single()[SubjectTable.discordUserId]
        }
        row.toReview(product, userId)
    }

    override fun setState(scope: AuditScope, id: Long, state: ReviewState, subject: Long?, reason: String, at: Instant) {
        scope.tx.run {
            ReviewTable.update({ ReviewTable.id eq id }) {
                it[ReviewTable.state] = state.name
                it[moderatedAt] = at.atOffset(ZoneOffset.UTC)
                it[moderatedBy] = subject
                it[moderationReason] = reason
                it[updatedAt] = CurrentTimestampWithTimeZone
            }
        }
    }

    override fun erase(scope: AuditScope, id: Long, subject: Long?, reason: String, at: Instant) {
        scope.tx.run {
            ReviewTable.update({ ReviewTable.id eq id }) {
                it[state] = ReviewState.DELETED.name
                it[body] = null
                it[authorName] = null
                it[rating] = null
                it[sourceUrl] = null
                it[moderatedAt] = at.atOffset(ZoneOffset.UTC)
                it[moderatedBy] = subject
                it[moderationReason] = reason
                it[updatedAt] = CurrentTimestampWithTimeZone
            }
        }
    }

    override fun insertImported(scope: AuditScope, review: ImportedReview): Long? = scope.tx.run {
        val stored = ReviewTable.insertIgnore {
            it[origin] = ReviewOrigin.IMPORTED.name
            it[importHash] = review.hash
            it[productId] = review.productId
            it[rating] = review.rating?.toShort()
            it[body] = review.text
            it[authorName] = review.author
            it[reviewedAt] = review.reviewedAt?.atOffset(ZoneOffset.UTC)
            it[sortAt] = (review.reviewedAt ?: Instant.EPOCH).atOffset(ZoneOffset.UTC)
            it[sourceUrl] = review.sourceUrl
        }
        if (stored.insertedCount == 0) null else stored[ReviewTable.id]
    }

    override fun findByHash(scope: AuditScope, hash: String): Review? = scope.tx.run {
        joined().selectAll().where { ReviewTable.importHash eq hash }.singleOrNull()?.toReview()
    }

    private fun insert(marketplace: Marketplace, listing: ListingRef, review: ReviewRecord): Boolean {
        val at = review.reviewedAt.truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC)
        return ReviewTable.insertIgnore {
            it[origin] = ReviewOrigin.MARKETPLACE.name
            it[ReviewTable.marketplace] = marketplace.name
            it[reviewRef] = review.reviewRef
            it[listingRef] = listing.externalId
            it[productId] = listing.productId
            it[rating] = review.rating.toShort()
            it[body] = review.text
            it[reviewedAt] = at
            it[sortAt] = at
            it[sourceUrl] = review.sourceUrl
            it[verifiedBuyer] = review.verifiedBuyer
        }.insertedCount > 0
    }

    private fun differs(row: ResultRow, listing: ListingRef, review: ReviewRecord): Boolean =
        row[ReviewTable.body] != review.text ||
            row[ReviewTable.rating]?.toInt() != review.rating ||
            row[ReviewTable.reviewedAt]?.toInstant() != review.reviewedAt.truncatedTo(ChronoUnit.MICROS) ||
            row[ReviewTable.sourceUrl] != review.sourceUrl ||
            row[ReviewTable.verifiedBuyer] != review.verifiedBuyer ||
            row[ReviewTable.listingRef] != listing.externalId ||
            row[ReviewTable.productId] != listing.productId ||
            row[ReviewTable.delistedAt] != null

    private fun refill(id: Long, listing: ListingRef, review: ReviewRecord) {
        val at = review.reviewedAt.truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC)
        ReviewTable.update({ (ReviewTable.id eq id) and (ReviewTable.state neq ReviewState.DELETED.name) }) {
            it[listingRef] = listing.externalId
            it[productId] = listing.productId
            it[rating] = review.rating.toShort()
            it[body] = review.text
            it[reviewedAt] = at
            it[sortAt] = at
            it[sourceUrl] = review.sourceUrl
            it[verifiedBuyer] = review.verifiedBuyer
            it[delistedAt] = null
            it[updatedAt] = CurrentTimestampWithTimeZone
        }
    }

    private fun listingOf(marketplace: Marketplace, listing: ListingRef): Op<Boolean> =
        (ReviewTable.marketplace eq marketplace.name) and (ReviewTable.listingRef eq listing.externalId)

    private fun joined() = ReviewTable
        .join(ProductTable, JoinType.LEFT, ReviewTable.productId, ProductTable.id)
        .join(SubjectTable, JoinType.LEFT, ReviewTable.moderatedBy, SubjectTable.id)

    private fun publicScope(productId: Long?): Op<Boolean> {
        val base = (ReviewTable.state eq ReviewState.VISIBLE.name) and ReviewTable.body.isNotNull() and ReviewTable.delistedAt.isNull() and
            ((ReviewTable.productId.isNull()) or (ProductTable.status eq ProductStatus.ACTIVE.name))
        return if (productId == null) base else base and (ReviewTable.productId eq productId)
    }

    private fun keyset(after: ReviewCursor?): Op<Boolean> {
        if (after == null) return Op.TRUE
        val at = after.sortAt.atOffset(ZoneOffset.UTC)
        return (ReviewTable.sortAt less at) or ((ReviewTable.sortAt eq at) and (ReviewTable.id less after.id))
    }

    private fun page(query: Query, limit: Int): ReviewPage {
        val rows = query.orderBy(ReviewTable.sortAt to SortOrder.DESC, ReviewTable.id to SortOrder.DESC).limit(limit + 1).map { it.toReview() }
        val shown = rows.take(limit)
        val next = if (rows.size > limit) shown.last().let { ReviewCursor(it.sortAt, it.id) } else null
        return ReviewPage(shown, next)
    }

    private fun aggregateOf(counts: Map<Int?, Int>): ReviewAggregate {
        val stars = (MIN_STARS..MAX_STARS).associateWith { counts[it] ?: 0 }
        return ReviewAggregate(count = counts.values.sum(), rated = stars.values.sum(), stars = stars)
    }

    private fun ResultRow.toReview(): Review {
        val product = getOrNull(ReviewTable.productId)?.let { ReviewProduct(it, this[ProductTable.slug], this[ProductTable.name]) }
        return toReview(product, getOrNull(SubjectTable.discordUserId))
    }

    private fun ResultRow.toReview(product: ReviewProduct?, moderatorUserId: Long?): Review = Review(
        id = this[ReviewTable.id],
        origin = ReviewOrigin.valueOf(this[ReviewTable.origin]),
        marketplace = this[ReviewTable.marketplace]?.let { Marketplace.valueOf(it) },
        reviewRef = this[ReviewTable.reviewRef],
        product = product,
        rating = this[ReviewTable.rating]?.toInt(),
        text = this[ReviewTable.body],
        author = this[ReviewTable.authorName],
        reviewedAt = this[ReviewTable.reviewedAt]?.toInstant(),
        sortAt = this[ReviewTable.sortAt].toInstant(),
        sourceUrl = this[ReviewTable.sourceUrl],
        verifiedBuyer = this[ReviewTable.verifiedBuyer],
        state = ReviewState.valueOf(this[ReviewTable.state]),
        moderation = this[ReviewTable.moderatedAt]?.let {
            ModerationMark(it.toInstant(), moderatorUserId, this[ReviewTable.moderationReason].orEmpty())
        },
        delisted = this[ReviewTable.delistedAt] != null,
        firstSeenAt = this[ReviewTable.firstSeenAt].toInstant(),
    )

    private companion object {
        const val IN_LIST_CHUNK = 500
        const val CANARY_MIN_STORED = 2
        const val MIN_STARS = 1
        const val MAX_STARS = 5
    }
}
