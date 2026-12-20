package gg.aquatic.bot.reviews.store

import gg.aquatic.bot.audit.AuditScope
import gg.aquatic.bot.audit.SubjectTable
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.reviews.ImportedReview
import gg.aquatic.bot.reviews.ModerationMark
import gg.aquatic.bot.reviews.Review
import gg.aquatic.bot.reviews.ReviewAggregate
import gg.aquatic.bot.reviews.ReviewFilter
import gg.aquatic.bot.reviews.ReviewPage
import gg.aquatic.bot.reviews.ReviewState
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.javatime.CurrentTimestampWithTimeZone
import org.jetbrains.exposed.v1.jdbc.Query
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Instant
import java.time.ZoneOffset

/** [ReviewStore] in the reviews table; the unique keys make an insert of a known review a no-op. */
class DatabaseReviewStore(private val database: Database) : ReviewStore {
    override suspend fun publicPage(limit: Int, after: ReviewCursor?): ReviewPage = database.transaction {
        page(joined().selectAll().where { PUBLIC_SCOPE and keyset(after) }, limit)
    }

    override suspend fun aggregate(): ReviewAggregate = database.transaction {
        val total = ReviewTable.id.count()
        val counts = joined().select(ReviewTable.rating, total).where { PUBLIC_SCOPE }.groupBy(ReviewTable.rating)
            .associate { it[ReviewTable.rating]?.toInt() to it[total].toInt() }
        aggregateOf(counts)
    }

    override suspend fun adminPage(filter: ReviewFilter, limit: Int, after: ReviewCursor?): ReviewPage = database.transaction {
        var condition: Op<Boolean> = keyset(after)
        filter.rating?.let { condition = condition and (ReviewTable.rating eq it.toShort()) }
        filter.state?.let { condition = condition and (ReviewTable.state eq it.name) }
        page(joined().selectAll().where { condition }, limit)
    }

    override suspend fun find(id: Long): Review? = database.transaction {
        joined().selectAll().where { ReviewTable.id eq id }.singleOrNull()?.toReview()
    }

    override fun lock(scope: AuditScope, id: Long): Review? = scope.tx.run {
        val row = ReviewTable.selectAll().where { ReviewTable.id eq id }.forUpdate().singleOrNull() ?: return@run null
        val userId = row[ReviewTable.moderatedBy]?.let { subject ->
            SubjectTable.selectAll().where { SubjectTable.id eq subject }.single()[SubjectTable.discordUserId]
        }
        row.toReview(userId)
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
                it[moderatedAt] = at.atOffset(ZoneOffset.UTC)
                it[moderatedBy] = subject
                it[moderationReason] = reason
                it[updatedAt] = CurrentTimestampWithTimeZone
            }
        }
    }

    override fun insertImported(scope: AuditScope, review: ImportedReview): Long? = scope.tx.run {
        val stored = ReviewTable.insertIgnore {
            it[importHash] = review.hash
            it[rating] = review.rating?.toShort()
            it[body] = review.text
            it[authorName] = review.author
            it[reviewedAt] = review.reviewedAt?.atOffset(ZoneOffset.UTC)
            it[sortAt] = (review.reviewedAt ?: Instant.EPOCH).atOffset(ZoneOffset.UTC)
        }
        if (stored.insertedCount == 0) null else stored[ReviewTable.id]
    }

    override fun findByHash(scope: AuditScope, hash: String): Review? = scope.tx.run {
        joined().selectAll().where { ReviewTable.importHash eq hash }.singleOrNull()?.toReview()
    }

    private fun joined() = ReviewTable.join(SubjectTable, JoinType.LEFT, ReviewTable.moderatedBy, SubjectTable.id)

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

    private fun ResultRow.toReview(): Review = toReview(getOrNull(SubjectTable.discordUserId))

    private fun ResultRow.toReview(moderatorUserId: Long?): Review = Review(
        id = this[ReviewTable.id],
        rating = this[ReviewTable.rating]?.toInt(),
        text = this[ReviewTable.body],
        author = this[ReviewTable.authorName],
        reviewedAt = this[ReviewTable.reviewedAt]?.toInstant(),
        sortAt = this[ReviewTable.sortAt].toInstant(),
        state = ReviewState.valueOf(this[ReviewTable.state]),
        moderation = this[ReviewTable.moderatedAt]?.let {
            ModerationMark(it.toInstant(), moderatorUserId, this[ReviewTable.moderationReason].orEmpty())
        },
        firstSeenAt = this[ReviewTable.firstSeenAt].toInstant(),
    )

    private companion object {
        val PUBLIC_SCOPE: Op<Boolean> = (ReviewTable.state eq ReviewState.VISIBLE.name) and ReviewTable.body.isNotNull()
        const val MIN_STARS = 1
        const val MAX_STARS = 5
    }
}
