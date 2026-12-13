package gg.aquatic.bot.marketplace

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditScope
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.license.LicenseStatus
import gg.aquatic.bot.license.LicenseStore
import gg.aquatic.bot.license.LicenseSync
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
 * complete answers at least [CONFIRM_AFTER] apart that did not list it, while the license is still within its last known
 * expiry; a temporary license that went missing after its end simply expired. A renewal never shortens a license.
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
    private val logger = LoggerFactory.getLogger(PurchasePoller::class.java)

    val marketplace: Marketplace get() = provider.marketplace

    suspend fun runOnce(now: Instant) {
        retryBlacklists(now)
        val state = links.pollState(marketplace)
        if (state.pausedUntil?.isAfter(now) == true) return
        var cursor = state.cursorId
        for (round in 1..MAX_BATCHES_PER_RUN) {
            val batch = links.batchAfter(marketplace, cursor, provider.maxBatch)
            if (batch.isEmpty()) {
                if (cursor != 0L) restart(cursor)
                return
            }
            val states = when (val answer = provider.refresh(batch.map { it.tracked() })) {
                is ProviderResult.Ok -> answer.value
                is ProviderResult.RateLimited -> {
                    pause(now, answer.wait)
                    return
                }
                is ProviderResult.Failed -> {
                    logger.warn("{} poll stopped, the next run asks again: {}", marketplace, answer.reason)
                    return
                }
                ProviderResult.InvalidClaim -> {
                    logger.warn("{} poll stopped, the provider refused a refresh", marketplace)
                    return
                }
            }
            val refunds = commit(batch, states, cursor, now) ?: return
            refunds.forEach { blacklist(it.id, it.payment, it.holder, now) }
            cursor = batch.last().id
        }
    }

    private suspend fun retryBlacklists(now: Instant) {
        for (row in links.pendingBlacklist(marketplace, PENDING_LIMIT)) {
            val holder = database.transaction { licenses.read(this, listOf(row.licenseId)).singleOrNull()?.holderDiscordId }
            if (holder == null) {
                logger.warn("Refunded {} purchase {} has no license to name a holder", marketplace, row.id)
                continue
            }
            blacklist(row.id, row.payment, holder, now)
        }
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
            logger.warn("The chargeback of {} purchase {} was not accepted, it is retried on the next run", marketplace, rowId)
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
        states: Map<PaymentRef, PurchaseState>,
        cursor: Long,
        now: Instant,
    ): List<Refund>? = audited.write(ACTOR, REASON) { scope ->
        scope.noChange()
        if (links.lockPollState(scope, marketplace).cursorId != cursor) return@write null
        val refunds = ArrayList<Refund>()
        for (listed in batch) {
            val row = links.lockRow(scope, listed.id)?.takeIf { it.status == PurchaseLinkStatus.ACTIVE } ?: continue
            when (val state = states[row.payment] ?: PurchaseState.Absent) {
                is PurchaseState.Active -> renew(scope, row, state.expiresAt, now)
                is PurchaseState.Ended -> when (state.kind) {
                    EndedKind.EXPIRED -> links.setStatus(scope, row.id, PurchaseLinkStatus.EXPIRED)
                    EndedKind.REFUNDED, EndedKind.DISPUTED -> refund(scope, row)?.let(refunds::add)
                }
                PurchaseState.Absent -> miss(scope, row, now)?.let(refunds::add)
            }
        }
        links.setCursor(scope, marketplace, batch.last().id)
        refunds
    }

    private fun renew(scope: AuditScope, row: PurchaseRecord, reported: Instant?, now: Instant) {
        val current = licenses.lock(scope, row.licenseId)?.expiresAt
        val next = if (reported == null || current == null) null else maxOf(current, reported)
        if (reported != null && current != null && reported.isBefore(current)) {
            logger.debug("{} purchase {} reports an expiry before the license's own, the license keeps its expiry", marketplace, row.id)
        }
        sync.apply(scope, row.licenseId, LicenseStatus.ACTIVE, next)
        links.recordSeen(scope, row.id, next, now)
    }

    private fun miss(scope: AuditScope, row: PurchaseRecord, now: Instant): Refund? {
        val knownEnd = row.lastExpiresAt
        if (knownEnd != null && !knownEnd.isAfter(now)) {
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
        private const val CONFIRM_MISSES = 2
        private val CONFIRM_AFTER = Duration.ofMinutes(30)
        private val ACTOR = Actor.System("marketplace-sync")
        private val REASON = checkNotNull(Reason.parse("marketplace purchases synchronised"))
    }
}
