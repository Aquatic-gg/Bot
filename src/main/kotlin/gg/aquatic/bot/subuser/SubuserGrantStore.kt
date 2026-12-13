package gg.aquatic.bot.subuser

import gg.aquatic.bot.audit.AuditAction
import gg.aquatic.bot.audit.AuditScope
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.Snapshot
import gg.aquatic.bot.reconcile.SubuserGrant
import gg.aquatic.bot.reconcile.SubuserGrants
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Clock
import java.time.ZoneOffset

/**
 * The persisted subuser grants. As [SubuserGrants] it answers from the transaction it is called in, and only for ACTIVE
 * grants: an invitation not yet accepted gives no access.
 */
class SubuserGrantStore(private val clock: Clock = Clock.systemUTC()) : SubuserGrants {
    override fun all(): List<SubuserGrant> =
        SubuserGrantTable.selectAll()
            .where { SubuserGrantTable.status eq SubuserStatus.ACTIVE.name }
            .map { SubuserGrant(it[SubuserGrantTable.licenseId], it[SubuserGrantTable.subuserDiscordId]) }

    /**
     * Ends every open grant of [licenseId], pending invitations included, one `subuser.end` entry each, and returns
     * the users who had access (were ACTIVE) so the caller can reconcile and tell them. The caller holds the license
     * row lock, so a concurrent accept cannot add a grant behind this call.
     */
    fun endAll(scope: AuditScope, licenseId: Long, kind: SubuserEndKind): List<Long> = scope.tx.run {
        val open = SubuserGrantTable.selectAll()
            .where { (SubuserGrantTable.licenseId eq licenseId) and (SubuserGrantTable.status neq SubuserStatus.ENDED.name) }
            .forUpdate()
            .map { Triple(it[SubuserGrantTable.id], it[SubuserGrantTable.subuserDiscordId], it[SubuserGrantTable.status]) }
        val endedAt = clock.instant().atOffset(ZoneOffset.UTC)
        open.forEach { (id, subuser, status) ->
            SubuserGrantTable.update({ SubuserGrantTable.id eq id }) {
                it[SubuserGrantTable.status] = SubuserStatus.ENDED.name
                it[SubuserGrantTable.endedAt] = endedAt
                it[endKind] = kind.name
            }
            scope.record(
                END,
                AuditTarget(AuditTargetKind.LICENSE, licenseId),
                Snapshot(mapOf("status" to status)),
                Snapshot(mapOf("status" to SubuserStatus.ENDED.name, "end_kind" to kind.name)),
                affected = subuser,
            )
        }
        open.filter { (_, _, status) -> status == SubuserStatus.ACTIVE.name }.map { (_, subuser, _) -> subuser }
    }

    /** Ends the invitations still waiting for [subuserId] as DECLINED, one `subuser.end` entry each; returns how many. */
    fun declinePending(scope: AuditScope, subuserId: Long): Int = scope.tx.run {
        val pending = SubuserGrantTable.selectAll()
            .where { (SubuserGrantTable.subuserDiscordId eq subuserId) and (SubuserGrantTable.status eq SubuserStatus.PENDING.name) }
            .forUpdate()
            .map { it[SubuserGrantTable.id] to it[SubuserGrantTable.licenseId] }
        val endedAt = clock.instant().atOffset(ZoneOffset.UTC)
        pending.forEach { (id, licenseId) ->
            SubuserGrantTable.update({ SubuserGrantTable.id eq id }) {
                it[status] = SubuserStatus.ENDED.name
                it[SubuserGrantTable.endedAt] = endedAt
                it[endKind] = SubuserEndKind.DECLINED.name
            }
            scope.record(
                END,
                AuditTarget(AuditTargetKind.LICENSE, licenseId),
                Snapshot(mapOf("status" to SubuserStatus.PENDING.name)),
                Snapshot(mapOf("status" to SubuserStatus.ENDED.name, "end_kind" to SubuserEndKind.DECLINED.name)),
                affected = subuserId,
            )
        }
        pending.size
    }

    private companion object {
        val END = AuditAction("subuser.end")
    }
}
