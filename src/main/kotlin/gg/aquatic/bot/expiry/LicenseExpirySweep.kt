package gg.aquatic.bot.expiry

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditAction
import gg.aquatic.bot.audit.AuditScope
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.audit.Snapshot
import gg.aquatic.bot.discord.DirectMessageResult
import gg.aquatic.bot.discord.DirectMessages
import gg.aquatic.bot.license.AccessPolicyStore
import gg.aquatic.bot.license.LicenseInactiveListener
import gg.aquatic.bot.license.LicenseStatus
import gg.aquatic.bot.license.LicenseTable
import gg.aquatic.bot.license.ReconcileTrigger
import gg.aquatic.bot.license.announce
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.product.ProductTable
import gg.aquatic.bot.subuser.SubuserEndKind
import gg.aquatic.bot.subuser.SubuserGrantStore
import gg.aquatic.bot.subuser.SubuserGrantTable
import gg.aquatic.bot.subuser.SubuserStatus
import kotlinx.coroutines.CancellationException
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.notExists
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/**
 * Warns the holder and the active subusers before a license expires, and ends the access once it has expired and its
 * product's grace has passed. The database is the timer: every notice and every expiry is first claimed by a row keyed
 * on the license and its `expires_at`, so a restart neither repeats nor skips one, and a renewal (a new `expires_at`)
 * arms fresh notices.
 *
 * A warning claim commits before the message is sent, so a crash between the two loses one message and never repeats
 * it. A closed or failed message is logged and never stops the run. The expiry itself only ends subuser grants and asks
 * for a reconcile; the roles follow from the license no longer granting.
 */
class LicenseExpirySweep(
    private val database: Database,
    private val transactions: AuditedTransactions,
    private val policies: AccessPolicyStore,
    private val grants: SubuserGrantStore,
    private val dms: DirectMessages,
    private val trigger: ReconcileTrigger,
    private val inactive: LicenseInactiveListener,
    private val clock: Clock,
) : ExpirySweep {
    override val name: String = "license-expiry"

    private val logger = LoggerFactory.getLogger(LicenseExpirySweep::class.java)

    override suspend fun run() {
        guarded("expiry") { expire() }
        guarded("warnings") { warn() }
    }

    private suspend fun guarded(phase: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            logger.error("License {} sweep failed, it runs again with the next run", phase, failure)
        }
    }

    private suspend fun warn() {
        val now = clock.instant()
        val candidates = database.transaction { warningCandidates(now) }
        candidates.forEach { candidate ->
            try {
                val warning = database.transaction { claimWarning(candidate, now) } ?: return@forEach
                tell(candidate.id, warning.messages)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                logger.error("The warning of license {} failed", candidate.id, failure)
            }
        }
    }

    private suspend fun expire() {
        val now = clock.instant()
        val due = database.transaction { expiryCandidates(now) }
        due.forEach { candidate ->
            try {
                transactions.write(ACTOR, REASON) { scope -> expireLocked(scope, candidate, now) }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                logger.error("The expiry of license {} failed", candidate.id, failure)
            }
        }
    }

    private fun JdbcTransaction.warningCandidates(now: Instant): List<Candidate> {
        val at = now.atOffset(ZoneOffset.UTC)
        val urgent = now.plus(requireNotNull(NoticeKind.WARN_1D.lead)).atOffset(ZoneOffset.UTC)
        val widest = now.plus(requireNotNull(NoticeKind.WARN_7D.lead)).atOffset(ZoneOffset.UTC)
        return LicenseTable.selectAll()
            .where {
                (LicenseTable.status eq LicenseStatus.ACTIVE.name) and
                    LicenseTable.holderDiscordId.isNotNull() and
                    (LicenseTable.staffSuspended eq false) and
                    (LicenseTable.expiresAt greater at) and
                    (LicenseTable.expiresAt lessEq widest) and
                    (
                        ((LicenseTable.expiresAt lessEq urgent) and notExists(noticeOf(NoticeKind.WARN_1D))) or
                            ((LicenseTable.expiresAt greater urgent) and notExists(noticeOf(NoticeKind.WARN_7D)))
                        )
            }
            .orderBy(LicenseTable.expiresAt)
            .limit(MAX_PER_RUN)
            .map { it.toCandidate() }
    }

    /** Takes the license row lock, so two instances and a concurrent renewal take turns; the claim is read and written under it. */
    private fun JdbcTransaction.claimWarning(candidate: Candidate, now: Instant): Warning? {
        val row = lock(candidate.id)
        if (row == null || !row.stillAt(candidate.expiresAt) || row[LicenseTable.staffSuspended]) return null
        val at = candidate.expiresAt.atOffset(ZoneOffset.UTC)
        val claimed = LicenseNoticeTable.selectAll()
            .where { (LicenseNoticeTable.licenseId eq candidate.id) and (LicenseNoticeTable.expiresAt eq at) }
            .mapTo(mutableSetOf()) { NoticeKind.valueOf(it[LicenseNoticeTable.kind]) }
        val plan = WarningPlan.of(candidate.expiresAt, now, claimed)
        plan.superseded.forEach { claim(candidate.id, it, candidate.expiresAt, delivered = false) }
        val kind = plan.send ?: return null
        claim(candidate.id, kind, candidate.expiresAt, delivered = true)
        val product = productName(candidate.productId)
        val whenText = "<t:${candidate.expiresAt.epochSecond}:F> (<t:${candidate.expiresAt.epochSecond}:R>)"
        val messages = linkedMapOf(
            candidate.holder to "Your license for $product expires on $whenText. Renew it to keep your access.",
        )
        activeSubusers(candidate.id).forEach {
            messages.putIfAbsent(it, "Your shared access to $product ends when the license behind it expires on $whenText.")
        }
        return Warning(messages)
    }

    private fun JdbcTransaction.expiryCandidates(now: Instant): List<Candidate> {
        val at = now.atOffset(ZoneOffset.UTC)
        val graces = policies.all(this).mapValues { it.value.grace }
        val due = mutableListOf<Candidate>()
        var after = 0L
        // Licenses still inside their grace are not claimed, so they would fill a page for good: walk the pages by id.
        while (due.size < MAX_PER_RUN) {
            val page = LicenseTable.selectAll()
                .where {
                    (LicenseTable.status eq LicenseStatus.ACTIVE.name) and
                        LicenseTable.holderDiscordId.isNotNull() and
                        LicenseTable.expiresAt.isNotNull() and
                        (LicenseTable.expiresAt lessEq at) and
                        (LicenseTable.id greater after) and
                        notExists(noticeOf(NoticeKind.EXPIRED))
                }
                .orderBy(LicenseTable.id)
                .limit(PAGE)
                .map { it.toCandidate() }
            due += page.filter { !it.expiresAt.plus(graces[it.productId] ?: Duration.ZERO).isAfter(now) }
            if (page.size < PAGE) break
            after = page.last().id
        }
        return due.take(MAX_PER_RUN)
    }

    /** One audited write: under the license row lock the expiry is checked again, so a renewal that got there first wins. */
    private fun expireLocked(scope: AuditScope, candidate: Candidate, now: Instant) = scope.tx.run {
        val row = lock(candidate.id)
        val grace = policies.of(this, candidate.productId).grace
        val stillDue = row != null && row[LicenseTable.status] == LicenseStatus.ACTIVE.name &&
            row.stillAt(candidate.expiresAt) && !candidate.expiresAt.plus(grace).isAfter(now)
        val claimed = stillDue && LicenseNoticeTable.selectAll()
            .where {
                (LicenseNoticeTable.licenseId eq candidate.id) and
                    (LicenseNoticeTable.kind eq NoticeKind.EXPIRED.name) and
                    (LicenseNoticeTable.expiresAt eq candidate.expiresAt.atOffset(ZoneOffset.UTC))
            }
            .any()
        if (!stillDue || claimed) {
            scope.noChange()
            return@run
        }
        claim(candidate.id, NoticeKind.EXPIRED, candidate.expiresAt, delivered = true)
        val ended = grants.endAll(scope, candidate.id, SubuserEndKind.LICENSE_ENDED)
        scope.record(
            EXPIRE,
            AuditTarget(AuditTargetKind.LICENSE, candidate.id),
            Snapshot(mapOf("expires_at" to candidate.expiresAt.toString())),
            Snapshot(mapOf("grace_hours" to grace.toHours().toString(), "subusers_ended" to ended.size.toString())),
            affected = candidate.holder,
        )
        val product = productName(candidate.productId)
        val messages = linkedMapOf(candidate.holder to "Your license for $product has expired, so your access to it has ended.")
        ended.forEach { messages.putIfAbsent(it, "Your shared access to $product ended because the license behind it expired.") }
        scope.afterCommit {
            trigger.enqueue(candidate.holder)
            ended.forEach { trigger.enqueue(it) }
            tell(candidate.id, messages)
            inactive.announce(candidate.id, candidate.holder, candidate.productId, logger)
        }
    }

    private suspend fun tell(licenseId: Long, messages: Map<Long, String>) {
        messages.forEach { (user, text) ->
            when (val result = dms.send(user, text)) {
                DirectMessageResult.Sent -> Unit
                DirectMessageResult.Closed -> logger.debug("A notice about license {} was not delivered: the member's DMs are closed", licenseId)
                is DirectMessageResult.Failed -> logger.warn("A notice about license {} was not delivered: {}", licenseId, result.reason)
            }
        }
    }

    private fun JdbcTransaction.lock(licenseId: Long): ResultRow? =
        LicenseTable.selectAll().where { (LicenseTable.id eq licenseId) and LicenseTable.holderDiscordId.isNotNull() }
            .forUpdate().singleOrNull()

    private fun ResultRow.stillAt(expiresAt: Instant): Boolean =
        this[LicenseTable.status] == LicenseStatus.ACTIVE.name && this[LicenseTable.expiresAt]?.toInstant() == expiresAt

    private fun claim(licenseId: Long, kind: NoticeKind, expiresAt: Instant, delivered: Boolean) {
        LicenseNoticeTable.insert {
            it[LicenseNoticeTable.licenseId] = licenseId
            it[LicenseNoticeTable.kind] = kind.name
            it[LicenseNoticeTable.expiresAt] = expiresAt.atOffset(ZoneOffset.UTC)
            it[LicenseNoticeTable.delivered] = delivered
        }
    }

    private fun noticeOf(kind: NoticeKind) = LicenseNoticeTable.selectAll().where {
        (LicenseNoticeTable.licenseId eq LicenseTable.id) and
            (LicenseNoticeTable.kind eq kind.name) and
            (LicenseNoticeTable.expiresAt eq LicenseTable.expiresAt)
    }

    private fun JdbcTransaction.productName(productId: Long): String =
        ProductTable.selectAll().where { ProductTable.id eq productId }.singleOrNull()?.get(ProductTable.name) ?: "your product"

    private fun JdbcTransaction.activeSubusers(licenseId: Long): List<Long> =
        SubuserGrantTable.selectAll()
            .where { (SubuserGrantTable.licenseId eq licenseId) and (SubuserGrantTable.status eq SubuserStatus.ACTIVE.name) }
            .map { checkNotNull(it[SubuserGrantTable.subuserDiscordId]) }

    private fun ResultRow.toCandidate() = Candidate(
        id = this[LicenseTable.id],
        productId = this[LicenseTable.productId],
        holder = checkNotNull(this[LicenseTable.holderDiscordId]),
        expiresAt = checkNotNull(this[LicenseTable.expiresAt]) { "License ${this[LicenseTable.id]} has no expiry" }.toInstant(),
    )

    private data class Candidate(val id: Long, val productId: Long, val holder: Long, val expiresAt: Instant)

    private class Warning(val messages: Map<Long, String>)

    private companion object {
        const val MAX_PER_RUN = 200
        const val PAGE = 200
        val ACTOR = Actor.System("license-expiry")
        val REASON = checkNotNull(Reason.parse("license expired"))
        val EXPIRE = AuditAction("license.expire")
    }
}
