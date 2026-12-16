package gg.aquatic.bot.verify.review

import gg.aquatic.bot.audit.AuditScope
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.punishment.PaymentRef
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.VarCharColumnType
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Instant
import java.time.ZoneOffset

/**
 * The stored verification reviews. A write takes the [AuditScope] of its caller and commits with the caller's audit entry; a
 * caller whose only change is here declares it with [AuditScope.noChange].
 */
class ReviewStore(private val database: Database) {
    /** Stores a PENDING review and returns its id, or null when the member already has a pending review of the product on that marketplace. */
    fun insert(
        scope: AuditScope,
        userId: Long,
        marketplace: Marketplace,
        productId: Long,
        paymentRef: String?,
        note: String?,
        proof: Proof,
    ): Long? = scope.tx.run {
        val stored = VerificationReviewTable.insertIgnore {
            it[userDiscordId] = userId
            it[VerificationReviewTable.marketplace] = marketplace.name
            it[VerificationReviewTable.productId] = productId
            it[VerificationReviewTable.paymentRef] = paymentRef
            it[VerificationReviewTable.note] = note
            it[proofName] = proof.name
            it[proofType] = proof.type
            it[proofSize] = proof.size
            it[proofUrl] = proof.url
            it[status] = ReviewStatus.PENDING.name
        }
        if (stored.insertedCount == 0) null else stored[VerificationReviewTable.id]
    }

    /** Holds the member's submissions until the transaction ends, so a cap read after it counts every review committed before. */
    fun lockMember(scope: AuditScope, userId: Long) {
        val key = "verification_review:$userId"
        scope.tx.exec("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", listOf(VarCharColumnType(MEMBER_KEY_LENGTH) to key)) { it.next() }
    }

    fun countPending(scope: AuditScope, userId: Long): Long = scope.tx.run {
        VerificationReviewTable.selectAll()
            .where { (VerificationReviewTable.userDiscordId eq userId) and (VerificationReviewTable.status eq ReviewStatus.PENDING.name) }
            .count()
    }

    /** The review [id] read without locking, or null when it is gone. */
    suspend fun find(id: Long): VerificationReview? = database.transaction {
        VerificationReviewTable.selectAll().where { VerificationReviewTable.id eq id }.singleOrNull()?.toReview()
    }

    /** The review [id] locked until the transaction ends, or null when it is gone. */
    fun lock(scope: AuditScope, id: Long): VerificationReview? = scope.tx.run {
        VerificationReviewTable.selectAll().where { VerificationReviewTable.id eq id }.forUpdate().singleOrNull()?.toReview()
    }

    /** The same row lock as a staff decision. PostgreSQL rechecks the predicate after waiting for another writer. */
    fun lockDue(scope: AuditScope, through: Instant, reminderAfter: Instant? = null): VerificationReview? = scope.tx.run {
        with(VerificationReviewTable) {
            val due = (status eq ReviewStatus.PENDING.name) and (createdAt lessEq through.atOffset(ZoneOffset.UTC))
            val eligible = if (reminderAfter == null) due else {
                due and (createdAt greater reminderAfter.atOffset(ZoneOffset.UTC)) and reminderAttemptedAt.isNull()
            }
            selectAll().where { eligible }.orderBy(createdAt to SortOrder.ASC, id to SortOrder.ASC)
                .limit(1).forUpdate().singleOrNull()?.toReview()
        }
    }

    fun markReminder(scope: AuditScope, reviewId: Long, at: Instant?) {
        scope.tx.run {
            VerificationReviewTable.update({
                (VerificationReviewTable.id eq reviewId) and (VerificationReviewTable.status eq ReviewStatus.PENDING.name)
            }) {
                it[reminderAttemptedAt] = at?.atOffset(ZoneOffset.UTC)
            }
        }
    }

    /** The member whose review of [payment] was approved, or null when none was. */
    fun approvedClaimant(scope: AuditScope, payment: PaymentRef): Long? = scope.tx.run { approvedHolder(payment) }

    /** [approvedClaimant] outside a write, for the staff flag that names the holder. */
    suspend fun approvedClaimantOf(payment: PaymentRef): Long? = database.transaction { approvedHolder(payment) }

    private fun approvedHolder(payment: PaymentRef): Long? =
        VerificationReviewTable.selectAll()
            .where {
                (VerificationReviewTable.marketplace eq payment.marketplace.name) and
                    (VerificationReviewTable.paymentRef eq payment.reference) and
                    (VerificationReviewTable.status eq ReviewStatus.APPROVED.name)
            }
            .singleOrNull()?.get(VerificationReviewTable.userDiscordId)

    /** The message that carries the review [id], recorded once it is posted. */
    fun attachMessage(scope: AuditScope, id: Long, messageId: Long) {
        scope.tx.run {
            VerificationReviewTable.update({ VerificationReviewTable.id eq id }) { it[VerificationReviewTable.messageId] = messageId }
        }
    }

    /** Moves a review out of PENDING; [licenseId] is the license an approval gave or found. */
    fun decide(scope: AuditScope, id: Long, status: ReviewStatus, decidedBy: Long?, licenseId: Long?, at: Instant) {
        scope.tx.run {
            VerificationReviewTable.update({ VerificationReviewTable.id eq id }) {
                it[VerificationReviewTable.status] = status.name
                it[VerificationReviewTable.decidedBy] = decidedBy
                it[decidedAt] = at.atOffset(ZoneOffset.UTC)
                it[VerificationReviewTable.licenseId] = licenseId
            }
        }
    }

    private companion object {
        const val MEMBER_KEY_LENGTH = 64
    }

    private fun ResultRow.toReview() = VerificationReview(
        id = this[VerificationReviewTable.id],
        userId = this[VerificationReviewTable.userDiscordId],
        marketplace = Marketplace.valueOf(this[VerificationReviewTable.marketplace]),
        productId = this[VerificationReviewTable.productId],
        paymentRef = this[VerificationReviewTable.paymentRef],
        note = this[VerificationReviewTable.note],
        proof = Proof(
            this[VerificationReviewTable.proofName],
            this[VerificationReviewTable.proofType],
            this[VerificationReviewTable.proofSize],
            this[VerificationReviewTable.proofUrl],
        ),
        status = ReviewStatus.valueOf(this[VerificationReviewTable.status]),
        messageId = this[VerificationReviewTable.messageId],
    )
}
