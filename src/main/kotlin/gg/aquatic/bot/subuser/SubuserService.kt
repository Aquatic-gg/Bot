package gg.aquatic.bot.subuser

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditScope
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.discord.ButtonMessages
import gg.aquatic.bot.discord.DirectButton
import gg.aquatic.bot.discord.DirectMessageResult
import gg.aquatic.bot.discord.DirectMessages
import gg.aquatic.bot.license.AccessPolicyStore
import gg.aquatic.bot.license.License
import gg.aquatic.bot.license.LicenseStore
import gg.aquatic.bot.license.ReconcileTrigger
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.product.ProductTable
import gg.aquatic.bot.punishment.BlacklistLookup
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Duration

/**
 * Sharing a license with other members. A holder invites by private message; the invitee must accept, and only then does
 * the grant give access. Each change is one audited write under the row lock of the license, the one lock an expiry, a
 * revocation, a renewal and every other subuser change on it also take, so they take turns. Reconciles and notices run
 * after the commit.
 *
 * The audit actor is the system: a subuser change is made by a member, not by staff, and the members stay in the entry
 * as the pseudonymous affected subject. Only [removeAsStaff] is audited under the staff member.
 */
class SubuserService(
    private val database: Database,
    private val audited: AuditedTransactions,
    private val licenses: LicenseStore,
    private val policies: AccessPolicyStore,
    private val grants: SubuserGrantStore,
    private val blacklist: BlacklistLookup,
    private val invitations: ButtonMessages,
    private val dms: DirectMessages,
    private val trigger: ReconcileTrigger,
    private val clock: Clock,
) {
    private val logger = LoggerFactory.getLogger(SubuserService::class.java)

    /**
     * [holder] invites [invitee] to share their license of [productId]. The caller has checked that the invitee is a human
     * member of the server; everything that depends on the database is decided here, under the holder's license locks.
     */
    suspend fun invite(holder: Long, productId: Long, invitee: Long): InviteResult {
        val stored = audited.write(ACTOR, INVITE_REASON) { scope -> storeInvite(scope, holder, productId, invitee) }
        if (stored !is InviteResult.Invited) return stored
        val buttons = listOf(
            DirectButton(SubuserButtonIds.accept(stored.grantId), "Accept"),
            DirectButton(SubuserButtonIds.decline(stored.grantId), "Decline", danger = true),
        )
        val text = "<@$holder> invited you to share their access to ${stored.productName}. " +
            "The invitation is valid for ${INVITE_LIFETIME.toDays()} days."
        return when (val sent = invitations.send(invitee, text, buttons)) {
            DirectMessageResult.Sent -> stored
            DirectMessageResult.Closed -> undeliverable(stored)
            is DirectMessageResult.Failed -> {
                logger.warn("An invitation to share access could not be delivered: {}", sent.reason)
                if (sent.timedOut) InviteResult.DeliveryUnconfirmed(stored.grantId, stored.productName) else undeliverable(stored)
            }
        }
    }

    /** [holder] removes [subuser], or withdraws the invitation still waiting for them. Removing a member who had access counts against the swap quota. */
    suspend fun remove(holder: Long, productId: Long, subuser: Long): RemoveResult =
        audited.write(ACTOR, REMOVE_REASON) { scope ->
            val ids = licenses.lockOf(scope, holder, productId).map { it.id }
            val grant = grants.openOf(scope.tx, ids, subuser) ?: return@write unchanged(scope, RemoveResult.NotSubuser)
            if (grant.status == SubuserStatus.ACTIVE) {
                val policy = policies.of(scope.tx, productId)
                val removed = grants.removedSince(scope.tx, ids, clock.instant().minus(policy.swapWindow))
                if (removed >= policy.swapLimit) {
                    return@write unchanged(scope, RemoveResult.QuotaReached(policy.swapLimit, policy.swapWindowDays))
                }
            }
            RemoveResult.Removed(endGrant(scope, grant, productId, "removed by the license holder"))
        }

    /**
     * Staff end [subuser]'s open grant on [holder]'s license of [productId], audited under [actor] and [reason]. A staff
     * decision is not rotation by the holder, so the holder's swap quota neither refuses it nor is checked; the grant ends
     * as REMOVED like a holder's removal and so counts in the holder's later swap window. Staff cannot act on their own license.
     */
    suspend fun removeAsStaff(actor: Actor.Staff, reason: Reason, holder: Long, productId: Long, subuser: Long): StaffRemoveResult =
        audited.write(actor, reason) { scope ->
            if (actor.discordUserId == holder) return@write unchanged(scope, StaffRemoveResult.OwnLicense)
            val ids = licenses.lockOf(scope, holder, productId).map { it.id }
            val grant = grants.openOf(scope.tx, ids, subuser) ?: return@write unchanged(scope, StaffRemoveResult.NotSubuser)
            StaffRemoveResult.Removed(endGrant(scope, grant, productId, "removed by staff"))
        }

    /** Ends [grant] as REMOVED and, after the commit, reconciles the subuser and, if they had access, tells them [why]. Returns whether they had access. */
    private fun endGrant(scope: AuditScope, grant: StoredGrant, productId: Long, why: String): Boolean {
        val hadAccess = grant.status == SubuserStatus.ACTIVE
        grants.end(scope, grant, SubuserEndKind.REMOVED)
        val product = productName(scope.tx, productId)
        scope.afterCommit {
            trigger.enqueue(grant.subuserId)
            if (hadAccess) tell(grant.subuserId, "Your shared access to $product was $why.")
        }
        return hadAccess
    }

    /** [clicker] accepts invitation [grantId]. Only the invited member can; anything else answers [InvitationAnswer.Unavailable]. */
    suspend fun accept(grantId: Long, clicker: Long): InvitationAnswer =
        audited.write(ACTOR, ACCEPT_REASON) { scope ->
            val (grant, license) = lockPending(scope, grantId, clicker) ?: return@write unchanged(scope, InvitationAnswer.Unavailable)
            val now = clock.instant()
            val policy = policies.of(scope.tx, license.productId)
            when {
                !grant.invitedAt.isAfter(now.minus(INVITE_LIFETIME)) -> {
                    grants.end(scope, grant, SubuserEndKind.EXPIRED)
                    InvitationAnswer.Expired
                }
                !license.grants(now, policy.grace) -> {
                    grants.end(scope, grant, SubuserEndKind.LICENSE_ENDED)
                    InvitationAnswer.LicenseInactive
                }
                blacklist.blacklisted(clicker, license.productId) -> unchanged(scope, InvitationAnswer.Blocked)
                else -> {
                    val held = licenses.readOf(scope.tx, license.holderDiscordId, license.productId).map { it.id }
                    // The invitation already takes a place; it only fails to fit when the limit was lowered after it was sent.
                    if (grants.countOpen(scope.tx, held, now.minus(INVITE_LIFETIME)) > policy.subuserLimit) {
                        return@write unchanged(scope, InvitationAnswer.LimitReached)
                    }
                    grants.activate(scope, grant)
                    val product = productName(scope.tx, license.productId)
                    scope.afterCommit {
                        trigger.enqueue(clicker)
                        tell(license.holderDiscordId, "<@$clicker> accepted your invitation to share $product.")
                    }
                    InvitationAnswer.Accepted(product)
                }
            }
        }

    /** [clicker] declines invitation [grantId]. */
    suspend fun decline(grantId: Long, clicker: Long): InvitationAnswer =
        audited.write(ACTOR, DECLINE_REASON) { scope ->
            val (grant, license) = lockPending(scope, grantId, clicker) ?: return@write unchanged(scope, InvitationAnswer.Unavailable)
            grants.end(scope, grant, SubuserEndKind.DECLINED)
            val product = productName(scope.tx, license.productId)
            scope.afterCommit { tell(license.holderDiscordId, "<@$clicker> declined your invitation to share $product.") }
            InvitationAnswer.Declined(product)
        }

    /** What [user] shares with others, and what others share with [user]. */
    suspend fun overview(user: Long): SubuserOverview = database.transaction {
        val cutoff = clock.instant().minus(INVITE_LIFETIME)
        val own = licenses.readOf(this, user)
        val shared = grants.sharedOn(this, own.map { it.id }, cutoff, LIST_LIMIT)
        val received = grants.receivedBy(this, user, cutoff, LIST_LIMIT)
        val behind = licenses.read(this, received.map { it.licenseId }).associateBy { it.id }
        val ownById = own.associateBy { it.id }
        val names = productNames(this, (own.map { it.productId } + behind.values.map { it.productId }).toSet())
        SubuserOverview(
            shared = shared.mapNotNull { grant ->
                ownById[grant.licenseId]?.let { SubuserOverview.Shared(names[it.productId].orEmpty(), grant.subuserId, grant.status, grant.invitedAt) }
            },
            received = received.mapNotNull { grant ->
                behind[grant.licenseId]?.let {
                    SubuserOverview.Received(names[it.productId].orEmpty(), it.holderDiscordId, grant.status, grant.invitedAt)
                }
            },
        )
    }

    private fun storeInvite(scope: AuditScope, holder: Long, productId: Long, invitee: Long): InviteResult {
        if (holder == invitee) return unchanged(scope, InviteResult.SelfInvite)
        val product = productName(scope.tx, productId)
        if (product.isEmpty()) return unchanged(scope, InviteResult.NotHolder)
        val now = clock.instant()
        val policy = policies.of(scope.tx, productId)
        val held = licenses.lockOf(scope, holder, productId)
        val granting = held.firstOrNull { it.grants(now, policy.grace) }
        if (granting == null || blacklist.blacklisted(holder, productId)) return unchanged(scope, InviteResult.NotHolder)
        if (policy.subuserLimit == 0 || policy.subuserRoleId == null) return unchanged(scope, InviteResult.Disabled)
        if (licenses.readOf(scope.tx, invitee, productId).any { it.grants(now, policy.grace) }) {
            return unchanged(scope, InviteResult.InviteeIsHolder)
        }
        if (blacklist.blacklisted(invitee, productId)) return unchanged(scope, InviteResult.InviteeBlocked)
        val ids = held.map { it.id }
        val cutoff = now.minus(INVITE_LIFETIME)
        val existing = grants.openOf(scope.tx, ids, invitee)
        if (existing != null) {
            if (existing.status != SubuserStatus.PENDING || existing.invitedAt.isAfter(cutoff)) {
                return unchanged(scope, if (existing.status == SubuserStatus.ACTIVE) InviteResult.AlreadySubuser else InviteResult.AlreadyInvited)
            }
            grants.end(scope, existing, SubuserEndKind.EXPIRED)
        }
        if (grants.countOpen(scope.tx, ids, cutoff) >= policy.subuserLimit) {
            return unchanged(scope, InviteResult.LimitReached(policy.subuserLimit))
        }
        return InviteResult.Invited(grants.invite(scope, granting.id, invitee, holder), product)
    }

    private suspend fun undeliverable(stored: InviteResult.Invited): InviteResult {
        audited.write(ACTOR, UNDELIVERABLE_REASON) { scope ->
            val (grant, _) = lockPending(scope, stored.grantId, null) ?: return@write scope.noChange()
            grants.end(scope, grant, SubuserEndKind.DECLINED)
        }
        return InviteResult.Undeliverable(stored.productName)
    }

    /**
     * The invitation [grantId] and its license, both locked (the license first), when the invitation is still PENDING and
     * [subuser] is the invited member; [subuser] null skips that check for the service's own cleanup.
     */
    private fun lockPending(scope: AuditScope, grantId: Long, subuser: Long?): Pair<StoredGrant, License>? {
        val seen = grants.find(scope.tx, grantId) ?: return null
        if (subuser != null && seen.subuserId != subuser) return null
        val license = licenses.lock(scope, seen.licenseId) ?: return null
        val grant = grants.lock(scope, grantId)?.takeIf { it.status == SubuserStatus.PENDING } ?: return null
        return grant to license
    }

    private fun productName(tx: JdbcTransaction, productId: Long): String = tx.run {
        ProductTable.selectAll().where { ProductTable.id eq productId }.singleOrNull()?.get(ProductTable.name).orEmpty()
    }

    private fun productNames(tx: JdbcTransaction, ids: Collection<Long>): Map<Long, String> = tx.run {
        if (ids.isEmpty()) return@run emptyMap()
        ProductTable.selectAll().where { ProductTable.id inList ids }.associate { it[ProductTable.id] to it[ProductTable.name] }
    }

    private fun <T : Any> unchanged(scope: AuditScope, result: T): T {
        scope.noChange()
        return result
    }

    private suspend fun tell(user: Long, text: String) {
        when (val result = dms.send(user, text)) {
            DirectMessageResult.Sent -> Unit
            DirectMessageResult.Closed -> logger.debug("A subuser notice was not delivered: the member's DMs are closed")
            is DirectMessageResult.Failed -> logger.warn("A subuser notice was not delivered: {}", result.reason)
        }
    }

    companion object {
        /** An invitation not answered within this time is void. */
        val INVITE_LIFETIME: Duration = Duration.ofDays(7)

        private const val LIST_LIMIT = 50
        private val ACTOR = Actor.System("subuser")
        private val INVITE_REASON = reason("a license holder invited a member to share access")
        private val REMOVE_REASON = reason("a license holder removed a subuser")
        private val ACCEPT_REASON = reason("the invited member accepted a shared access")
        private val DECLINE_REASON = reason("the invited member declined a shared access")
        private val UNDELIVERABLE_REASON = reason("the invitation could not be delivered")

        private fun reason(text: String): Reason = checkNotNull(Reason.parse(text)) { "Invalid reason: $text" }
    }
}
