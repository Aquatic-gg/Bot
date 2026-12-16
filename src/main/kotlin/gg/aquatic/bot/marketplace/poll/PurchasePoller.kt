package gg.aquatic.bot.marketplace.poll

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditScope
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.license.LicenseStatus
import gg.aquatic.bot.license.LicenseStore
import gg.aquatic.bot.license.LicenseSync
import gg.aquatic.bot.marketplace.EndedKind
import gg.aquatic.bot.marketplace.MarketplaceProvider
import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.marketplace.PurchaseState
import gg.aquatic.bot.marketplace.store.PurchaseLinkStatus
import gg.aquatic.bot.marketplace.store.PurchaseLinks
import gg.aquatic.bot.marketplace.store.PurchaseRecord
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.punishment.ChargebackHook
import gg.aquatic.bot.punishment.PaymentRef
import gg.aquatic.bot.punishment.PunishResult
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.Instant

/**
 * Keeps the licenses of one marketplace's purchases in step with what the marketplace says, a batch at a time from a stored
 * cursor. The provider is asked outside any transaction; its answer and the cursor move commit together, so a failed or
 * rate-limited call changes nothing but the pause and the next run asks about the same purchases.
 *
 * A marketplace without a refund signal reports a refund only as a purchase that is gone. That is acted on after two
 * complete answers at least [CONFIRM_AFTER] apart that did not list it, while the end the marketplace last reported has not
 * passed; a temporary purchase that went missing after that end simply expired, whatever staff extended the license to.
 * A renewal never shortens a license. An answer that lists none of the purchases of a batch counts no miss; a batch of one is
 * asked together with the neighbouring active purchase, and a lone active purchase has no one to be told apart from a wrong
 * token by, so it counts no miss until another is tracked (its end date still expires it).
 * A batch the provider cannot read is halved until the unreadable purchase stands alone and is skipped.
 */
class PurchasePoller(
    private val provider: MarketplaceProvider,
    private val database: Database,
    private val audited: AuditedTransactions,
    private val links: PurchaseLinks,
    private val licenses: LicenseStore,
    private val sync: LicenseSync,
    private val chargebacks: ChargebackHook,
) {
    // Keep existing log filters working across the package move.
    private val logger = LoggerFactory.getLogger("gg.aquatic.bot.marketplace.PurchasePoller")

    // Chargebacks the punishment store answered without accepting, so one that never is does not fill every run's batch of pending ones.
    private val rejected = HashMap<Long, Instant>()

    val marketplace: Marketplace get() = provider.marketplace

    suspend fun runOnce(now: Instant) {
        retryBlacklists(now)
        val state = links.pollState(marketplace)
        if (state.pausedUntil?.isAfter(now) == true) return
        var cursor = state.cursorId
        var size = provider.maxBatch
        var unreadable = 0
        var advanced = 0
        var canaryOff = false
        while (advanced < MAX_BATCHES_PER_RUN) {
            val batch = links.batchAfter(marketplace, cursor, size)
            if (batch.isEmpty()) {
                if (cursor != 0L) restart(cursor)
                return
            }
            val canary = if (batch.size == 1 && !canaryOff && provider.maxBatch > 1) links.canaryFor(marketplace, batch.single().id) else null
            val states = when (val answer = provider.refresh((if (canary == null) batch else batch + canary).map { it.tracked() })) {
                is ProviderResult.Ok -> answer.value
                is ProviderResult.RateLimited -> {
                    pause(now, answer.wait)
                    return
                }
                is ProviderResult.Failed -> {
                    if (!answer.unreadable || ++unreadable > MAX_UNREADABLE) {
                        logger.warn("{} poll stopped, the next run asks again: {}", marketplace, answer.reason)
                        return
                    }
                    if (batch.size > 1) {
                        size = (batch.size + 1) / 2
                        continue
                    }
                    if (canary != null) {
                        canaryOff = true
                        continue
                    }
                    if (!skip(batch.single(), cursor)) return
                    cursor = batch.single().id
                    size = provider.maxBatch
                    canaryOff = false
                    advanced++
                    continue
                }
                ProviderResult.InvalidClaim -> {
                    logger.warn("{} poll stopped, the provider refused a refresh", marketplace)
                    return
                }
            }
            val refunds = commit(batch, canary, states, cursor, now) ?: return
            refunds.forEach { blacklist(it.id, it.payment, it.holder, now) }
            cursor = batch.last().id
            canaryOff = false
            advanced++
        }
    }

    private suspend fun retryBlacklists(now: Instant) {
        rejected.values.removeIf { !it.isAfter(now) }
        for (row in links.pendingBlacklist(marketplace, PENDING_LIMIT, rejected.keys)) {
            val holder = database.transaction { licenses.read(this, listOf(row.licenseId)).singleOrNull()?.holderDiscordId }
            if (holder == null) {
                logger.warn("Refunded {} purchase {} has no license to name a holder", marketplace, row.id)
                continue
            }
            blacklist(row.id, row.payment, holder, now)
        }
    }

    /** Leaves a purchase the provider cannot read behind, unchanged, so the purchases after it are still refreshed; false when another poller moved the cursor. */
    private suspend fun skip(row: PurchaseRecord, cursor: Long): Boolean {
        val skipped = audited.write(ACTOR, REASON) { scope ->
            scope.noChange()
            if (links.lockPollState(scope, marketplace).cursorId != cursor) return@write false
            links.setCursor(scope, marketplace, row.id)
            true
        }
        if (skipped) logger.warn("{} purchase {} could not be read from the marketplace's answer, it is skipped until the next pass", marketplace, row.id)
        return skipped
    }

    private suspend fun blacklist(rowId: Long, payment: PaymentRef, holder: Long, now: Instant) {
        val done = try {
            when (chargebacks.chargeback(payment, holder)) {
                is PunishResult.Created, is PunishResult.PaymentAdded, PunishResult.PaymentKnown, is PunishResult.AlreadyActive -> true
                else -> false
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            logger.error("The chargeback of {} purchase {} failed, it is retried on the next run", marketplace, rowId, failure)
            return
        }
        if (!done) {
            if (rejected.size < MAX_REJECTED) rejected[rowId] = now.plus(REJECTED_BACKOFF)
            logger.warn("The chargeback of {} purchase {} was not accepted, it is retried in {}", marketplace, rowId, REJECTED_BACKOFF)
            return
        }
        audited.write(ACTOR, REASON) { scope ->
            scope.noChange()
            links.markBlacklisted(scope, rowId, now)
        }
    }

    private suspend fun pause(now: Instant, wait: Duration) {
        audited.write(ACTOR, REASON) { scope ->
            scope.noChange()
            links.lockPollState(scope, marketplace)
            links.pauseUntil(scope, marketplace, now.plus(wait))
        }
        logger.info("{} poll paused for {}", marketplace, wait)
    }

    private suspend fun restart(cursor: Long) {
        audited.write(ACTOR, REASON) { scope ->
            scope.noChange()
            if (links.lockPollState(scope, marketplace).cursorId == cursor) links.setCursor(scope, marketplace, 0L)
        }
    }

    /** The refunds this batch confirmed, or null when another poller moved the cursor first and the batch was dropped. */
    private suspend fun commit(
        batch: List<PurchaseRecord>,
        canary: PurchaseRecord?,
        states: Map<PaymentRef, PurchaseState>,
        cursor: Long,
        now: Instant,
    ): List<Refund>? = audited.write(ACTOR, REASON) { scope ->
        scope.noChange()
        if (links.lockPollState(scope, marketplace).cursorId != cursor) return@write null
        val refunds = ArrayList<Refund>()
        // An answer that lists none of several purchases is more likely a wrong token or an empty page than that all of them were refunded;
        // a one-row batch has the canary to say so, and with none the answer cannot be told from one.
        val asked = if (canary == null) batch else batch + canary
        val listsNone = asked.size < 2 || asked.all { (states[it.payment] ?: PurchaseState.Absent) == PurchaseState.Absent }
        var withheld = 0
        for (listed in batch) {
            val row = links.lockRow(scope, listed.id)?.takeIf { it.status == PurchaseLinkStatus.ACTIVE } ?: continue
            when (val state = states[row.payment] ?: PurchaseState.Absent) {
                is PurchaseState.Active ->
                    if (state.expiresAt?.isAfter(now) == false) links.setStatus(scope, row.id, PurchaseLinkStatus.EXPIRED)
                    else renew(scope, row, state.expiresAt, now)
                is PurchaseState.Ended -> when (state.kind) {
                    EndedKind.EXPIRED -> links.setStatus(scope, row.id, PurchaseLinkStatus.EXPIRED)
                    EndedKind.REFUNDED, EndedKind.DISPUTED -> refund(scope, row)?.let(refunds::add)
                }
                PurchaseState.Absent -> {
                    if (listsNone && !endedBy(row, now)) withheld++ else miss(scope, row, now)?.let(refunds::add)
                }
            }
        }
        if (withheld > 0) {
            logger.error("{} answered about {} purchases without listing any, no miss is counted; check the token and the account it belongs to", marketplace, asked.size)
        }
        links.setCursor(scope, marketplace, batch.last().id)
        refunds
    }

    private fun endedBy(row: PurchaseRecord, now: Instant): Boolean = row.lastExpiresAt?.isAfter(now) == false

    /** The marketplace's end is the license's own only until staff extend it, so the license is never shortened, and never given an end it did not have. */
    private fun renew(scope: AuditScope, row: PurchaseRecord, reported: Instant?, now: Instant) {
        val current = licenses.lock(scope, row.licenseId)?.expiresAt
        val next = links.nextExpiry(current, reported)
        if (reported != null && current != null && reported.isBefore(current)) {
            logger.debug("{} purchase {} reports an expiry before the license's own, the license keeps its expiry", marketplace, row.id)
        }
        sync.apply(scope, row.licenseId, LicenseStatus.ACTIVE, next)
        links.recordSeen(scope, row.id, reported, now)
    }

    private fun miss(scope: AuditScope, row: PurchaseRecord, now: Instant): Refund? {
        if (endedBy(row, now)) {
            links.setStatus(scope, row.id, PurchaseLinkStatus.EXPIRED)
            return null
        }
        val first = row.firstMissedAt ?: now
        val misses = row.misses + 1
        if (misses >= CONFIRM_MISSES && Duration.between(first, now) >= CONFIRM_AFTER) return refund(scope, row)
        links.recordMiss(scope, row.id, misses, first)
        return null
    }

    private fun refund(scope: AuditScope, row: PurchaseRecord): Refund? {
        val license = licenses.lock(scope, row.licenseId)
        if (license != null) sync.apply(scope, row.licenseId, LicenseStatus.REFUNDED, license.expiresAt)
        links.setStatus(scope, row.id, PurchaseLinkStatus.REFUNDED)
        return license?.let { Refund(row.id, row.payment, it.holderDiscordId) }
    }

    private class Refund(val id: Long, val payment: PaymentRef, val holder: Long)

    companion object {
        const val MAX_BATCHES_PER_RUN = 10
        private const val PENDING_LIMIT = 20
        private const val MAX_UNREADABLE = 12
        private const val MAX_REJECTED = 200
        private val REJECTED_BACKOFF = Duration.ofHours(6)
        private const val CONFIRM_MISSES = 2
        private val CONFIRM_AFTER = Duration.ofMinutes(30)
        private val ACTOR = Actor.System("marketplace-sync")
        private val REASON = checkNotNull(Reason.parse("marketplace purchases synchronised"))
    }
}
