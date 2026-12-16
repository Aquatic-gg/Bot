package gg.aquatic.bot.lookup

import gg.aquatic.bot.audit.AccessSubjects
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.license.AccessPolicyStore
import gg.aquatic.bot.license.License
import gg.aquatic.bot.license.LicenseStore
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.product.ProductTable
import gg.aquatic.bot.punishment.PunishmentStore
import gg.aquatic.bot.staff.audit.StaffAuditAction
import gg.aquatic.bot.staff.audit.StaffAuditEvent
import gg.aquatic.bot.staff.audit.StaffAuditOutcome
import gg.aquatic.bot.staff.audit.StaffAuditTrail
import gg.aquatic.bot.subuser.StoredGrant
import gg.aquatic.bot.subuser.SubuserGrantStore
import gg.aquatic.bot.subuser.SubuserService
import gg.aquatic.bot.ticket.TicketStore
import kotlinx.coroutines.CancellationException
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Instant

/**
 * The one read path to a member's licenses, subuser grants, active punishments and recent tickets, for the signed API and
 * for the staff lookup command. Every read is one database transaction and is recorded as a staff access in the trail
 * from in here, so no caller can look a member up without it being audited. A failing trail is logged and does not refuse
 * the lookup, the contract of [StaffAuditTrail].
 */
class UserLookup(
    private val database: Database,
    private val licenses: LicenseStore,
    private val grants: SubuserGrantStore,
    private val punishments: PunishmentStore,
    private val policies: AccessPolicyStore,
    private val trail: StaffAuditTrail,
    private val clock: Clock,
) {
    private val logger = LoggerFactory.getLogger(UserLookup::class.java)

    /** The profile of [userId], empty for a member the bot has no data on. [path] is the route template the access is recorded under. */
    suspend fun profile(actor: Actor.Staff, roleIds: Set<Long>, userId: Long, path: String): UserProfile {
        val now = clock.instant()
        val (profile, subjects) = database.transaction {
            val access = AccessSubjects.read(this, actor.discordUserId, userId)
            val cutoff = now.minus(SubuserService.INVITE_LIFETIME)
            val own = licenses.readOf(this, userId)
            val shared = grants.sharedOn(this, own.map { it.id }, cutoff, GRANT_LIMIT)
            val received = grants.receivedBy(this, userId, cutoff, GRANT_LIMIT)
            val behind = licenses.read(this, received.map { it.licenseId }).associateBy { it.id }
            val active = punishments.activeOf(this, userId)
            val tickets = TicketStore.recentOf(this, userId, TICKET_LIMIT)
            val refs = products(
                this,
                own.map { it.productId } + behind.values.map { it.productId } + active.mapNotNull { it.productId } + tickets.map { it.productId },
            )
            val ownById = own.associateBy { it.id }
            UserProfile(
                userId = userId,
                licenses = own.map { held(this, it, refs, now) },
                shared = shared.mapNotNull { grant -> ownById[grant.licenseId]?.let { view(grant, it, grant.subuserId, refs) } },
                received = received.mapNotNull { grant -> behind[grant.licenseId]?.let { view(grant, it, it.holderDiscordId, refs) } },
                punishments = active.map { UserProfile.Punished(it.id, it.type, it.productId?.let(refs::get), it.createdAt, it.expiresAt) },
                tickets = tickets.map {
                    UserProfile.Opened(it.id, ref(refs, it.productId), it.status, it.priority, it.openedAt, it.closedAt, it.threadId)
                },
            ) to access
        }
        record(actor, roleIds, StaffAuditAction.USER_LOOKUP, path, userId, subjects)
        return profile
    }

    /** The newest [HISTORY_LIMIT] punishments of [userId], recorded as an access like [profile]; empty for a member with none. */
    suspend fun punishments(actor: Actor.Staff, roleIds: Set<Long>, userId: Long, path: String): PunishmentHistory {
        val (history, subjects) = database.transaction {
            val access = AccessSubjects.read(this, actor.discordUserId, userId)
            val (rows, total) = punishments.historyOf(this, userId, HISTORY_LIMIT)
            val refs = products(this, rows.mapNotNull { it.productId })
            PunishmentHistory(
                userId = userId,
                entries = rows.map { PunishmentHistory.Past(it.id, it.type, it.productId?.let(refs::get), it.createdAt, it.expiresAt, it.endedAt, it.endKind) },
                older = (total - rows.size).coerceAtLeast(0),
            ) to access
        }
        record(actor, roleIds, StaffAuditAction.PUNISHMENT_LIST, path, userId, subjects)
        return history
    }

    /** License [licenseId] with its holder and open grants, or null when there is none; a miss is not an access and is not recorded. */
    suspend fun license(actor: Actor.Staff, roleIds: Set<Long>, licenseId: Long, path: String): LicenseDetail? {
        val now = clock.instant()
        val (detail, subjects) = database.transaction {
            val license = licenses.read(this, listOf(licenseId)).singleOrNull() ?: return@transaction null
            val access = AccessSubjects.read(this, actor.discordUserId, license.holderDiscordId)
            val open = grants.sharedOn(this, listOf(licenseId), now.minus(SubuserService.INVITE_LIFETIME), GRANT_LIMIT)
            val refs = products(this, listOf(license.productId))
            LicenseDetail(license.holderDiscordId, held(this, license, refs, now), open.map { view(it, license, it.subuserId, refs) }) to access
        } ?: return null
        record(actor, roleIds, StaffAuditAction.LICENSE_VIEW, path, detail.holderId, subjects)
        return detail
    }

    private fun held(tx: JdbcTransaction, license: License, refs: Map<Long, UserProfile.ProductRef>, now: Instant) = UserProfile.Held(
        licenseId = license.id,
        product = ref(refs, license.productId),
        source = license.source,
        status = license.status,
        staffSuspended = license.staffSuspended,
        expiresAt = license.expiresAt,
        granting = license.grants(now, policies.of(tx, license.productId).grace),
    )

    private fun view(grant: StoredGrant, license: License, memberId: Long, refs: Map<Long, UserProfile.ProductRef>) =
        UserProfile.Grant(license.id, ref(refs, license.productId), memberId, grant.status, grant.invitedAt)

    private fun ref(refs: Map<Long, UserProfile.ProductRef>, productId: Long) = refs[productId] ?: UserProfile.ProductRef(productId, "", "")

    private fun products(tx: JdbcTransaction, ids: Collection<Long>): Map<Long, UserProfile.ProductRef> = tx.run {
        val distinct = ids.toSet()
        if (distinct.isEmpty()) return@run emptyMap()
        ProductTable.selectAll().where { ProductTable.id inList distinct }
            .associate { it[ProductTable.id] to UserProfile.ProductRef(it[ProductTable.id], it[ProductTable.slug], it[ProductTable.name]) }
    }

    private suspend fun record(
        actor: Actor.Staff,
        roleIds: Set<Long>,
        action: StaffAuditAction,
        path: String,
        subjectId: Long,
        subjects: AccessSubjects,
    ) {
        try {
            trail.record(
                StaffAuditEvent.of(
                    clock.instant(), actor.discordUserId, roleIds, action, StaffAuditOutcome.SUCCEEDED, path,
                    subjectId = subjectId, subjects = subjects,
                ),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger.warn("The staff access {} by {} could not be recorded", action.key, actor.discordUserId, failure)
        }
    }

    private companion object {
        const val GRANT_LIMIT = 50
        const val TICKET_LIMIT = 10
        const val HISTORY_LIMIT = 50
    }
}
