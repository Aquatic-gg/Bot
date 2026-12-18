package gg.aquatic.bot.lookup

import gg.aquatic.bot.audit.AccessSubjects
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.license.LicenseCursor
import gg.aquatic.bot.license.LicenseFilter
import gg.aquatic.bot.license.LicenseSort
import gg.aquatic.bot.license.LicenseStore
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.punishment.PunishmentStore
import gg.aquatic.bot.staff.audit.StaffAuditAction
import gg.aquatic.bot.staff.audit.StaffAuditEvent
import gg.aquatic.bot.staff.audit.StaffAuditOutcome
import gg.aquatic.bot.staff.audit.StaffAuditTrail
import gg.aquatic.bot.subuser.SubuserGrantFilter
import gg.aquatic.bot.subuser.SubuserGrantStore
import gg.aquatic.bot.subuser.SubuserService
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import java.time.Clock

/**
 * The paged staff lists across members: licenses, open subuser grants and active punishments. Each page is one database
 * transaction with a fixed number of reads however many rows it holds, and is recorded as a staff access from in here
 * with the kinds of filter used, never their values. A failing trail is logged and does not refuse the list.
 */
class StaffLists(
    private val database: Database,
    private val licenses: LicenseStore,
    private val grants: SubuserGrantStore,
    private val punishments: PunishmentStore,
    private val trail: StaffAuditTrail,
    private val clock: Clock,
) {
    private val logger = LoggerFactory.getLogger(StaffLists::class.java)

    /** [limit] licenses after [cursor], which must be of [sort]'s kind. [path] is the route template the access is recorded under. */
    suspend fun licenses(
        actor: Actor.Staff,
        roleIds: Set<Long>,
        filter: LicenseFilter,
        sort: LicenseSort,
        cursor: LicenseCursor?,
        limit: Int,
        path: String,
    ): Page<LicenseRow> {
        val now = clock.instant()
        val (page, subjects) = database.transaction {
            val access = AccessSubjects.read(this, actor.discordUserId, null)
            val read = licenses.page(this, filter, sort, cursor, limit + 1, now)
            val shown = read.take(limit)
            val refs = ProductRefs.read(this, shown.map { it.productId })
            val open = grants.countOpenByLicense(this, shown.map { it.id }, now.minus(SubuserService.INVITE_LIFETIME))
            val rows = shown.map {
                LicenseRow(
                    licenseId = it.id,
                    holderId = it.holderDiscordId,
                    product = ProductRefs.of(refs, it.productId),
                    source = it.source,
                    status = it.status,
                    state = it.state(now),
                    staffSuspended = it.staffSuspended,
                    expiresAt = it.expiresAt,
                    openSubusers = open[it.id] ?: 0L,
                )
            }
            val next = if (read.size > limit) shown.last().let { last ->
                LicenseCursors.encode(
                    when (sort) {
                        LicenseSort.NEWEST -> LicenseCursor.Newest(last.id)
                        LicenseSort.EXPIRY -> LicenseCursor.Expiry(last.expiresAt, last.id)
                    },
                )
            } else null
            Page(rows, next) to access
        }
        val kinds = listOfNotNull(
            "product".takeIf { filter.productId != null },
            "state".takeIf { filter.state != null },
            "holder".takeIf { filter.holderDiscordId != null },
            "expires_before".takeIf { filter.expiresBefore != null },
        )
        record(actor, roleIds, StaffAuditAction.LICENSE_LIST, path, kinds, subjects)
        return page
    }

    /** [limit] open grants older than [before] (an id), newest first. */
    suspend fun subusers(
        actor: Actor.Staff,
        roleIds: Set<Long>,
        filter: SubuserGrantFilter,
        before: Long?,
        limit: Int,
        path: String,
    ): Page<SubuserRow> {
        val now = clock.instant()
        val (page, subjects) = database.transaction {
            val access = AccessSubjects.read(this, actor.discordUserId, null)
            val read = grants.openPage(this, filter, before, limit + 1, now.minus(SubuserService.INVITE_LIFETIME))
            val shown = read.take(limit)
            val refs = ProductRefs.read(this, shown.map { it.productId })
            val rows = shown.map {
                SubuserRow(
                    grantId = it.grant.id,
                    licenseId = it.grant.licenseId,
                    product = ProductRefs.of(refs, it.productId),
                    holderId = it.holderDiscordId,
                    granteeId = it.grant.subuserId,
                    status = it.grant.status,
                    since = it.invitedAt,
                )
            }
            Page(rows, if (read.size > limit) shown.last().grant.id.toString() else null) to access
        }
        val kinds = listOfNotNull(
            "holder".takeIf { filter.holderDiscordId != null },
            "grantee".takeIf { filter.granteeDiscordId != null },
            "product".takeIf { filter.productId != null },
        )
        record(actor, roleIds, StaffAuditAction.SUBUSER_LIST, path, kinds, subjects)
        return page
    }

    /** [limit] punishments active now with an id below [before], newest first. */
    suspend fun activePunishments(actor: Actor.Staff, roleIds: Set<Long>, before: Long?, limit: Int, path: String): Page<ActivePunishmentRow> {
        val (page, subjects) = database.transaction {
            val access = AccessSubjects.read(this, actor.discordUserId, null)
            val read = punishments.activePage(this, before, limit + 1)
            val shown = read.take(limit)
            val refs = ProductRefs.read(this, shown.mapNotNull { it.punishment.productId })
            val issues = punishments.createEntries(this, shown)
            val rows = shown.map {
                val punishment = it.punishment
                val issue = issues[punishment.id]
                ActivePunishmentRow(
                    id = punishment.id,
                    type = punishment.type,
                    memberId = it.memberId,
                    product = punishment.productId?.let { id -> ProductRefs.of(refs, id) },
                    reason = issue?.reason,
                    issuer = issue?.actor,
                    createdAt = punishment.createdAt,
                    expiresAt = punishment.expiresAt,
                )
            }
            Page(rows, if (read.size > limit) shown.last().punishment.id.toString() else null) to access
        }
        record(actor, roleIds, StaffAuditAction.ACTIVE_PUNISHMENT_LIST, path, emptyList(), subjects)
        return page
    }

    private suspend fun record(
        actor: Actor.Staff,
        roleIds: Set<Long>,
        action: StaffAuditAction,
        path: String,
        kinds: List<String>,
        subjects: AccessSubjects,
    ) {
        try {
            trail.record(
                StaffAuditEvent.of(
                    clock.instant(), actor.discordUserId, roleIds, action, StaffAuditOutcome.SUCCEEDED, path,
                    detail = kinds.joinToString(","), subjects = subjects,
                ),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger.warn("The staff access {} by {} could not be recorded", action.key, actor.discordUserId, failure)
        }
    }
}
