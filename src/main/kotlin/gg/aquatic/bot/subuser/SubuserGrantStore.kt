package gg.aquatic.bot.subuser

import gg.aquatic.bot.audit.AuditAction
import gg.aquatic.bot.audit.AuditScope
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.Snapshot
import gg.aquatic.bot.reconcile.SubuserGrant
import gg.aquatic.bot.reconcile.SubuserGrants
import gg.aquatic.bot.license.LicenseTable
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.Query
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * The persisted subuser grants. As [SubuserGrants] it answers from the transaction it is called in, and only for ACTIVE
 * grants: an invitation not yet accepted gives no access.
 */
class SubuserGrantStore(private val clock: Clock = Clock.systemUTC()) : SubuserGrants {
    override fun all(): List<SubuserGrant> =
        SubuserGrantTable.selectAll()
            .where { SubuserGrantTable.status eq SubuserStatus.ACTIVE.name }
            .map { SubuserGrant(it[SubuserGrantTable.licenseId], checkNotNull(it[SubuserGrantTable.subuserDiscordId])) }

    override fun of(userId: Long): List<SubuserGrant> =
        SubuserGrantTable.selectAll()
            .where { (SubuserGrantTable.status eq SubuserStatus.ACTIVE.name) and (SubuserGrantTable.subuserDiscordId eq userId) }
            .map { SubuserGrant(it[SubuserGrantTable.licenseId], userId) }

    /**
     * Ends every open grant of [licenseId], pending invitations included, one `subuser.end` entry each, and returns
     * the users who had access (were ACTIVE) so the caller can reconcile and tell them. The caller holds the license
     * row lock, so a concurrent accept cannot add a grant behind this call.
     */
    fun endAll(scope: AuditScope, licenseId: Long, kind: SubuserEndKind): List<Long> = scope.tx.run {
        val open = SubuserGrantTable.selectAll()
            .where { (SubuserGrantTable.licenseId eq licenseId) and (SubuserGrantTable.status neq SubuserStatus.ENDED.name) }
            .forUpdate()
            .map { Triple(it[SubuserGrantTable.id], checkNotNull(it[SubuserGrantTable.subuserDiscordId]), it[SubuserGrantTable.status]) }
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

    fun find(tx: JdbcTransaction, id: Long): StoredGrant? = tx.run {
        SubuserGrantTable.selectAll().where { (SubuserGrantTable.id eq id) and SubuserGrantTable.subuserDiscordId.isNotNull() }
            .singleOrNull()?.toGrant()
    }

    /** Reads [id] and takes its row lock; take the license row lock first, as [endAll] callers do. */
    fun lock(scope: AuditScope, id: Long): StoredGrant? = scope.tx.run {
        SubuserGrantTable.selectAll().where { (SubuserGrantTable.id eq id) and SubuserGrantTable.subuserDiscordId.isNotNull() }
            .forUpdate().singleOrNull()?.toGrant()
    }

    /** The grant of [subuserId] on any of [licenseIds] that has not ended, an invitation included. */
    fun openOf(tx: JdbcTransaction, licenseIds: Collection<Long>, subuserId: Long): StoredGrant? = tx.run {
        if (licenseIds.isEmpty()) return@run null
        SubuserGrantTable.selectAll()
            .where {
                (SubuserGrantTable.licenseId inList licenseIds) and (SubuserGrantTable.subuserDiscordId eq subuserId) and
                    (SubuserGrantTable.status neq SubuserStatus.ENDED.name)
            }
            .firstOrNull()?.toGrant()
    }

    /** How many grants of [licenseIds] take up a place: ACTIVE ones and invitations sent after [freshAfter]. */
    fun countOpen(tx: JdbcTransaction, licenseIds: Collection<Long>, freshAfter: Instant): Long = tx.run {
        if (licenseIds.isEmpty()) return@run 0L
        SubuserGrantTable.selectAll().where { (SubuserGrantTable.licenseId inList licenseIds) and open(freshAfter) }.count()
    }

    /** How many open grants (as [countOpen]) each of [licenseIds] has; a license with none has no entry. One grouped read. */
    fun countOpenByLicense(tx: JdbcTransaction, licenseIds: Collection<Long>, freshAfter: Instant): Map<Long, Long> = tx.run {
        if (licenseIds.isEmpty()) return@run emptyMap()
        val count = SubuserGrantTable.id.count()
        SubuserGrantTable.select(SubuserGrantTable.licenseId, count)
            .where { (SubuserGrantTable.licenseId inList licenseIds) and open(freshAfter) }
            .groupBy(SubuserGrantTable.licenseId)
            .associate { it[SubuserGrantTable.licenseId] to it[count] }
    }

    /**
     * Up to [limit] open grants (as [sharedOn]) matching [filter], newest first, those with an id below [before] when it
     * is given. A grant whose grantee was erased is not listed.
     */
    fun openPage(tx: JdbcTransaction, filter: SubuserGrantFilter, before: Long?, limit: Int, freshAfter: Instant): List<ListedGrant> = tx.run {
        require(limit > 0) { "limit must be positive: $limit" }
        openPageQuery(filter, before, freshAfter).limit(limit).map { row ->
            ListedGrant(row.toGrant(), row[LicenseTable.productId], row[LicenseTable.holderDiscordId])
        }
    }

    internal fun openPageQuery(filter: SubuserGrantFilter, before: Long?, freshAfter: Instant): Query {
        val terms = listOfNotNull(
            open(freshAfter),
            SubuserGrantTable.subuserDiscordId.isNotNull(),
            filter.holderDiscordId?.let { LicenseTable.holderDiscordId eq it },
            filter.granteeDiscordId?.let { SubuserGrantTable.subuserDiscordId eq it },
            filter.productId?.let { LicenseTable.productId eq it },
            before?.let { SubuserGrantTable.id less it },
        )
        return SubuserGrantTable.join(LicenseTable, JoinType.INNER, SubuserGrantTable.licenseId, LicenseTable.id)
            .selectAll()
            .where { terms.reduce { all, next -> all and next } }
            .orderBy(SubuserGrantTable.id, SortOrder.DESC)
    }

    /** How many grants of [licenseIds] the holder removed after [since]; invitations withdrawn before an accept never had access and do not count. */
    fun removedSince(tx: JdbcTransaction, licenseIds: Collection<Long>, since: Instant): Long = tx.run {
        if (licenseIds.isEmpty()) return@run 0L
        SubuserGrantTable.selectAll()
            .where {
                (SubuserGrantTable.licenseId inList licenseIds) and (SubuserGrantTable.endKind eq SubuserEndKind.REMOVED.name) and
                    SubuserGrantTable.acceptedAt.isNotNull() and (SubuserGrantTable.endedAt greater since.atOffset(ZoneOffset.UTC))
            }
            .count()
    }

    /** The grants and live invitations on [licenseIds], oldest first, at most [limit]. */
    fun sharedOn(tx: JdbcTransaction, licenseIds: Collection<Long>, freshAfter: Instant, limit: Int): List<StoredGrant> = tx.run {
        if (licenseIds.isEmpty()) return@run emptyList()
        SubuserGrantTable.selectAll().where { (SubuserGrantTable.licenseId inList licenseIds) and open(freshAfter) }
            .orderBy(SubuserGrantTable.id).limit(limit).map { it.toGrant() }
    }

    /** The grants and live invitations [subuserId] has received, oldest first, at most [limit]. */
    fun receivedBy(tx: JdbcTransaction, subuserId: Long, freshAfter: Instant, limit: Int): List<StoredGrant> = tx.run {
        SubuserGrantTable.selectAll().where { (SubuserGrantTable.subuserDiscordId eq subuserId) and open(freshAfter) }
            .orderBy(SubuserGrantTable.id).limit(limit).map { it.toGrant() }
    }

    /** Stores a PENDING invitation of [subuserId] on [licenseId] and records `subuser.invite`; the caller holds the license row lock. */
    fun invite(scope: AuditScope, licenseId: Long, subuserId: Long, holderId: Long): Long = scope.tx.run {
        val now = clock.instant().atOffset(ZoneOffset.UTC)
        val id = SubuserGrantTable.insert {
            it[SubuserGrantTable.licenseId] = licenseId
            it[subuserDiscordId] = subuserId
            it[status] = SubuserStatus.PENDING.name
            it[invitedAt] = now
        }[SubuserGrantTable.id]
        scope.record(
            INVITE,
            AuditTarget(AuditTargetKind.LICENSE, licenseId),
            null,
            Snapshot(mapOf("grant" to id.toString(), "status" to SubuserStatus.PENDING.name, "holder" to scope.pseudonym(holderId))),
            affected = subuserId,
        )
        id
    }

    /** Turns the invitation [grant] into an active grant and records `subuser.accept`; the caller holds the locks. */
    fun activate(scope: AuditScope, grant: StoredGrant) = scope.tx.run {
        SubuserGrantTable.update({ SubuserGrantTable.id eq grant.id }) {
            it[status] = SubuserStatus.ACTIVE.name
            it[acceptedAt] = clock.instant().atOffset(ZoneOffset.UTC)
        }
        scope.record(
            ACCEPT,
            AuditTarget(AuditTargetKind.LICENSE, grant.licenseId),
            Snapshot(mapOf("status" to grant.status.name)),
            Snapshot(mapOf("status" to SubuserStatus.ACTIVE.name)),
            affected = grant.subuserId,
        )
    }

    /** Ends [grant] as [kind] and records `subuser.end`; the caller holds the locks. */
    fun end(scope: AuditScope, grant: StoredGrant, kind: SubuserEndKind) = scope.tx.run {
        SubuserGrantTable.update({ SubuserGrantTable.id eq grant.id }) {
            it[status] = SubuserStatus.ENDED.name
            it[endedAt] = clock.instant().atOffset(ZoneOffset.UTC)
            it[endKind] = kind.name
        }
        scope.record(
            END,
            AuditTarget(AuditTargetKind.LICENSE, grant.licenseId),
            Snapshot(mapOf("status" to grant.status.name)),
            Snapshot(mapOf("status" to SubuserStatus.ENDED.name, "end_kind" to kind.name)),
            affected = grant.subuserId,
        )
    }

    private fun open(freshAfter: Instant): Op<Boolean> =
        (SubuserGrantTable.status eq SubuserStatus.ACTIVE.name) or
            ((SubuserGrantTable.status eq SubuserStatus.PENDING.name) and (SubuserGrantTable.invitedAt greater freshAfter.atOffset(ZoneOffset.UTC)))

    private fun ResultRow.toGrant() = StoredGrant(
        id = this[SubuserGrantTable.id],
        licenseId = this[SubuserGrantTable.licenseId],
        subuserId = checkNotNull(this[SubuserGrantTable.subuserDiscordId]),
        status = SubuserStatus.valueOf(this[SubuserGrantTable.status]),
        invitedAt = this[SubuserGrantTable.invitedAt].toInstant(),
        acceptedAt = this[SubuserGrantTable.acceptedAt]?.toInstant(),
    )

    private companion object {
        val END = AuditAction("subuser.end")
        val INVITE = AuditAction("subuser.invite")
        val ACCEPT = AuditAction("subuser.accept")
    }
}
