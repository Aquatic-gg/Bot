package gg.aquatic.bot.marketplace

import gg.aquatic.bot.audit.AuditScope
import gg.aquatic.bot.license.LicenseTable
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.punishment.PaymentRef
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.VarCharColumnType
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.notInList
import org.jetbrains.exposed.v1.javatime.CurrentTimestampWithTimeZone
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * The stored marketplace purchases and the poll state of each marketplace. A write takes the [AuditScope] of its caller and
 * commits with the caller's audit entry; a caller whose only change is here declares it with [AuditScope.noChange]. A
 * payment links to one license: [insert] answers [PurchaseInsert.AlreadyClaimed] for a payment that is stored.
 */
class PurchaseLinks(private val database: Database) {
    /** Stores a purchase of [productId] that gave [licenseId]; a license holds at most one purchase, so a second row for it fails. */
    fun insert(
        scope: AuditScope,
        payment: PaymentRef,
        buyerRef: String,
        productId: Long,
        licenseId: Long,
        expiresAt: Instant?,
    ): PurchaseInsert = scope.tx.run {
        val stored = MarketplacePurchaseTable.insertIgnore {
            it[marketplace] = payment.marketplace.name
            it[paymentRef] = payment.reference
            it[MarketplacePurchaseTable.buyerRef] = buyerRef
            it[MarketplacePurchaseTable.productId] = productId
            it[MarketplacePurchaseTable.licenseId] = licenseId
            it[state] = PurchaseLinkStatus.ACTIVE.name
            it[lastExpiresAt] = expiresAt?.utc()
        }.insertedCount > 0
        val row = checkNotNull(MarketplacePurchaseTable.selectAll().where { ofPayment(payment) }.singleOrNull()) {
            "License $licenseId already holds a purchase, so ${payment.marketplace} payment ${payment.reference} was not stored"
        }
        if (stored) PurchaseInsert.Inserted(row.toRecord()) else PurchaseInsert.AlreadyClaimed(row[MarketplacePurchaseTable.licenseId])
    }

    /** The purchase of [payment], read without locking. */
    suspend fun find(payment: PaymentRef): PurchaseRecord? = database.transaction {
        MarketplacePurchaseTable.selectAll().where { ofPayment(payment) }.singleOrNull()?.toRecord()
    }

    /** The row [id] locked until the transaction ends, or null when it is gone. */
    fun lockRow(scope: AuditScope, id: Long): PurchaseRecord? = scope.tx.run {
        MarketplacePurchaseTable.selectAll().where { MarketplacePurchaseTable.id eq id }.forUpdate().singleOrNull()?.toRecord()
    }

    /** The Discord id of the member whose license [payment] gave, or null when the payment is not linked; read without locking. */
    suspend fun claimantOf(payment: PaymentRef): Long? = database.transaction {
        val licenseId = MarketplacePurchaseTable.selectAll().where { ofPayment(payment) }.singleOrNull()
            ?.get(MarketplacePurchaseTable.licenseId) ?: return@transaction null
        LicenseTable.selectAll().where { LicenseTable.id eq licenseId }.singleOrNull()?.get(LicenseTable.holderDiscordId)
    }

    /** [claimantOf] inside the caller's transaction, for a caller that already holds [lockPayment]. */
    fun claimantIn(scope: AuditScope, payment: PaymentRef): Long? = scope.tx.run {
        val licenseId = MarketplacePurchaseTable.selectAll().where { ofPayment(payment) }.singleOrNull()
            ?.get(MarketplacePurchaseTable.licenseId) ?: return@run null
        LicenseTable.selectAll().where { LicenseTable.id eq licenseId }.singleOrNull()?.get(LicenseTable.holderDiscordId)
    }

    /**
     * Holds the claim on [payment] until the transaction ends, so two members claiming it at once take turns. A caller that
     * reads [claimantOf] and then links takes this first and reads again under it.
     */
    fun lockPayment(scope: AuditScope, payment: PaymentRef) {
        val key = "marketplace_purchase:${payment.marketplace.name}:${payment.reference}"
        scope.tx.exec("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", listOf(VarCharColumnType(PAYMENT_KEY_LENGTH) to key)) { it.next() }
    }

    /** The purchase of [payment] locked until the transaction ends, or null when none is stored. */
    fun lockByPayment(scope: AuditScope, payment: PaymentRef): PurchaseRecord? = scope.tx.run {
        MarketplacePurchaseTable.selectAll().where { ofPayment(payment) }.forUpdate().singleOrNull()?.toRecord()
    }

    /** At most [limit] active purchases of [marketplace] with an id above [afterId], in id order, read without locking. */
    suspend fun batchAfter(marketplace: Marketplace, afterId: Long, limit: Int): List<PurchaseRecord> = database.transaction {
        MarketplacePurchaseTable.selectAll()
            .where {
                (MarketplacePurchaseTable.marketplace eq marketplace.name) and
                    (MarketplacePurchaseTable.state eq PurchaseLinkStatus.ACTIVE.name) and
                    (MarketplacePurchaseTable.id greater afterId)
            }
            .orderBy(MarketplacePurchaseTable.id, SortOrder.ASC)
            .limit(limit)
            .map { it.toRecord() }
    }

    /**
     * The active purchase of [marketplace] next to [id], the one before it or else the one after it, read without locking; a one-row
     * batch asks about it too, so an answer that lists neither is told from a refund.
     */
    suspend fun canaryFor(marketplace: Marketplace, id: Long): PurchaseRecord? = database.transaction {
        val active = (MarketplacePurchaseTable.marketplace eq marketplace.name) and (MarketplacePurchaseTable.state eq PurchaseLinkStatus.ACTIVE.name)
        MarketplacePurchaseTable.selectAll().where { active and (MarketplacePurchaseTable.id less id) }
            .orderBy(MarketplacePurchaseTable.id, SortOrder.DESC).limit(1).singleOrNull()?.toRecord()
            ?: MarketplacePurchaseTable.selectAll().where { active and (MarketplacePurchaseTable.id greater id) }
                .orderBy(MarketplacePurchaseTable.id, SortOrder.ASC).limit(1).singleOrNull()?.toRecord()
    }

    /** The status of the purchase of [payment] read without locking, or null when none is stored. */
    fun peekStatus(scope: AuditScope, payment: PaymentRef): PurchaseLinkStatus? = scope.tx.run {
        MarketplacePurchaseTable.selectAll().where { ofPayment(payment) }.singleOrNull()
            ?.let { PurchaseLinkStatus.valueOf(it[MarketplacePurchaseTable.state]) }
    }

    /** At most [limit] refunded purchases of [marketplace] whose payment is not blacklisted yet and whose id is not in [except], oldest first. */
    suspend fun pendingBlacklist(marketplace: Marketplace, limit: Int, except: Collection<Long> = emptyList()): List<PurchaseRecord> = database.transaction {
        MarketplacePurchaseTable.selectAll()
            .where {
                (MarketplacePurchaseTable.marketplace eq marketplace.name) and
                    (MarketplacePurchaseTable.state eq PurchaseLinkStatus.REFUNDED.name) and
                    MarketplacePurchaseTable.blacklistedAt.isNull() and
                    (MarketplacePurchaseTable.id notInList except)
            }
            .orderBy(MarketplacePurchaseTable.id, SortOrder.ASC)
            .limit(limit)
            .map { it.toRecord() }
    }

    /** True when [buyerRef] bought [productId] on [marketplace] and the purchase was not refunded; an ended temporary license still counts. */
    suspend fun isVerifiedBuyer(marketplace: Marketplace, buyerRef: String, productId: Long): Boolean = database.transaction {
        MarketplacePurchaseTable.selectAll()
            .where {
                (MarketplacePurchaseTable.marketplace eq marketplace.name) and
                    (MarketplacePurchaseTable.buyerRef eq buyerRef) and
                    (MarketplacePurchaseTable.productId eq productId) and
                    (MarketplacePurchaseTable.state inList VERIFYING)
            }
            .limit(1)
            .any()
    }

    /**
     * A sighting of an active purchase: clears the misses and keeps the end the marketplace reported. That end is stored as
     * the marketplace gave it, apart from the license's own expiry, which staff may have extended: it is what an absent
     * purchase is judged against.
     */
    fun recordSeen(scope: AuditScope, id: Long, expiresAt: Instant?, at: Instant) {
        scope.tx.run {
            MarketplacePurchaseTable.update({ MarketplacePurchaseTable.id eq id }) {
                it[misses] = 0
                it[firstMissedAt] = null
                it[lastSeenAt] = at.utc()
                it[lastExpiresAt] = expiresAt?.utc()
            }
        }
    }

    /** The expiry a license gets when the marketplace reports [reported]: never earlier than [current], and open-ended when either is. */
    fun nextExpiry(current: Instant?, reported: Instant?): Instant? =
        if (reported == null || current == null) null else maxOf(current, reported)

    /** A complete answer that did not list the purchase: [misses] so far, the first at [firstMissedAt]. */
    fun recordMiss(scope: AuditScope, id: Long, misses: Int, firstMissedAt: Instant) {
        scope.tx.run {
            MarketplacePurchaseTable.update({ MarketplacePurchaseTable.id eq id }) {
                it[MarketplacePurchaseTable.misses] = misses.coerceIn(0, MAX_MISSES).toShort()
                it[MarketplacePurchaseTable.firstMissedAt] = firstMissedAt.utc()
            }
        }
    }

    fun setStatus(scope: AuditScope, id: Long, status: PurchaseLinkStatus) {
        scope.tx.run {
            MarketplacePurchaseTable.update({ MarketplacePurchaseTable.id eq id }) { it[state] = status.name }
        }
    }

    fun markBlacklisted(scope: AuditScope, id: Long, at: Instant) {
        scope.tx.run {
            MarketplacePurchaseTable.update({ MarketplacePurchaseTable.id eq id }) { it[blacklistedAt] = at.utc() }
        }
    }

    /** The poll state of [marketplace] read without locking; a marketplace never polled starts at cursor 0, unpaused. */
    suspend fun pollState(marketplace: Marketplace): PollState = database.transaction {
        MarketplacePollStateTable.selectAll().where { MarketplacePollStateTable.marketplace eq marketplace.name }
            .singleOrNull()?.toPollState() ?: PollState(0L, null)
    }

    /** Creates the poll state of [marketplace] on first use and locks it until the transaction ends, so two pollers take turns. */
    fun lockPollState(scope: AuditScope, marketplace: Marketplace): PollState = scope.tx.run {
        MarketplacePollStateTable.insertIgnore { it[MarketplacePollStateTable.marketplace] = marketplace.name }
        checkNotNull(
            MarketplacePollStateTable.selectAll().where { MarketplacePollStateTable.marketplace eq marketplace.name }.forUpdate().singleOrNull(),
        ) { "Poll state of $marketplace vanished inside its own transaction" }.toPollState()
    }

    fun setCursor(scope: AuditScope, marketplace: Marketplace, cursorId: Long) {
        scope.tx.run {
            MarketplacePollStateTable.update({ MarketplacePollStateTable.marketplace eq marketplace.name }) {
                it[MarketplacePollStateTable.cursorId] = cursorId
                it[updatedAt] = CurrentTimestampWithTimeZone
            }
        }
    }

    fun pauseUntil(scope: AuditScope, marketplace: Marketplace, until: Instant?) {
        scope.tx.run {
            MarketplacePollStateTable.update({ MarketplacePollStateTable.marketplace eq marketplace.name }) {
                it[pausedUntil] = until?.utc()
                it[updatedAt] = CurrentTimestampWithTimeZone
            }
        }
    }

    private fun ofPayment(payment: PaymentRef) =
        (MarketplacePurchaseTable.marketplace eq payment.marketplace.name) and (MarketplacePurchaseTable.paymentRef eq payment.reference)

    private fun Instant.utc(): OffsetDateTime = atOffset(ZoneOffset.UTC)

    private fun ResultRow.toRecord() = PurchaseRecord(
        id = this[MarketplacePurchaseTable.id],
        payment = PaymentRef(Marketplace.valueOf(this[MarketplacePurchaseTable.marketplace]), this[MarketplacePurchaseTable.paymentRef]),
        buyerRef = this[MarketplacePurchaseTable.buyerRef],
        productId = this[MarketplacePurchaseTable.productId],
        licenseId = this[MarketplacePurchaseTable.licenseId],
        status = PurchaseLinkStatus.valueOf(this[MarketplacePurchaseTable.state]),
        lastExpiresAt = this[MarketplacePurchaseTable.lastExpiresAt]?.toInstant(),
        misses = this[MarketplacePurchaseTable.misses].toInt(),
        firstMissedAt = this[MarketplacePurchaseTable.firstMissedAt]?.toInstant(),
        lastSeenAt = this[MarketplacePurchaseTable.lastSeenAt]?.toInstant(),
        blacklistedAt = this[MarketplacePurchaseTable.blacklistedAt]?.toInstant(),
    )

    private fun ResultRow.toPollState() = PollState(
        cursorId = this[MarketplacePollStateTable.cursorId],
        pausedUntil = this[MarketplacePollStateTable.pausedUntil]?.toInstant(),
    )

    private companion object {
        const val MAX_MISSES = 10
        const val PAYMENT_KEY_LENGTH = 160
        val VERIFYING = listOf(PurchaseLinkStatus.ACTIVE.name, PurchaseLinkStatus.EXPIRED.name)
    }
}
