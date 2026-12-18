package gg.aquatic.bot.license

import gg.aquatic.bot.audit.AuditAction
import gg.aquatic.bot.audit.AuditScope
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.Snapshot
import gg.aquatic.bot.persistence.Database
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.core.statements.UpdateStatement
import org.jetbrains.exposed.v1.javatime.CurrentTimestampWithTimeZone
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.Query
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Instant
import java.time.ZoneOffset

/**
 * Licenses and every change to them. A write takes the [AuditScope] of its caller, so it commits with its audit entry,
 * and asks [trigger] to reconcile the holder only after that commit. A write that changes nothing records nothing and
 * answers [LicenseChange.Unchanged] or [LicenseChange.Missing] instead of failing the transaction.
 */
class LicenseStore(
    private val database: Database,
    private val trigger: ReconcileTrigger = ReconcileTrigger.None,
) {
    /** [productId] must name an existing product; the database refuses any other. */
    fun create(
        scope: AuditScope,
        productId: Long,
        holderDiscordId: Long,
        source: LicenseSource,
        expiresAt: Instant? = null,
    ): License = scope.tx.run {
        val id = LicenseTable.insert {
            it[LicenseTable.productId] = productId
            it[LicenseTable.holderDiscordId] = holderDiscordId
            it[origin] = source.name
            it[status] = LicenseStatus.ACTIVE.name
            it[LicenseTable.expiresAt] = expiresAt?.atOffset(ZoneOffset.UTC)
        }[LicenseTable.id]
        val created = checkNotNull(find(id)) { "License $id vanished inside its own transaction" }
        scope.record(
            CREATE,
            target(id),
            after = Snapshot(
                mapOf(
                    "product" to productId.toString(),
                    "holder" to scope.pseudonym(holderDiscordId),
                    "source" to source.name,
                    "status" to created.status.name,
                    "expires_at" to expiresAt?.toString(),
                    "staff_suspended" to created.staffSuspended.toString(),
                ),
            ),
            affected = holderDiscordId,
        )
        reconcileAfterCommit(scope, holderDiscordId)
        created
    }

    fun setStatus(scope: AuditScope, id: Long, status: LicenseStatus): LicenseChange =
        change(scope, id, SET_STATUS, { mapOf("status" to it.status.name) }, mapOf("status" to status.name)) {
            it[LicenseTable.status] = status.name
        }

    fun setStaffSuspended(scope: AuditScope, id: Long, suspended: Boolean): LicenseChange =
        change(
            scope, id, SET_STAFF_SUSPENDED,
            { mapOf("staff_suspended" to it.staffSuspended.toString()) },
            mapOf("staff_suspended" to suspended.toString()),
        ) {
            it[LicenseTable.staffSuspended] = suspended
        }

    /** A null [expiresAt] means the license does not expire. */
    fun setExpiry(scope: AuditScope, id: Long, expiresAt: Instant?): LicenseChange =
        change(scope, id, SET_EXPIRY, { mapOf("expires_at" to it.expiresAt?.toString()) }, mapOf("expires_at" to expiresAt?.toString())) {
            it[LicenseTable.expiresAt] = expiresAt?.atOffset(ZoneOffset.UTC)
        }

    /** A staff revocation: status REVOKED and staff-suspended in one update and one audit entry, so no sync can undo it. */
    fun revoke(scope: AuditScope, id: Long): LicenseChange =
        change(
            scope, id, REVOKE,
            { mapOf("status" to it.status.name, "staff_suspended" to it.staffSuspended.toString()) },
            mapOf("status" to LicenseStatus.REVOKED.name, "staff_suspended" to true.toString()),
        ) {
            it[LicenseTable.status] = LicenseStatus.REVOKED.name
            it[LicenseTable.staffSuspended] = true
        }

    /** Takes the row lock of [id], so an expiry, a renewal or a grant accept waits for the caller's write. */
    fun lock(scope: AuditScope, id: Long): License? = scope.tx.run {
        LicenseTable.selectAll().where { (LicenseTable.id eq id) and LicenseTable.holderDiscordId.isNotNull() }
            .forUpdate().singleOrNull()?.toLicense()
    }

    /** Takes the row locks of every license [holderDiscordId] has of [productId], whatever its status. */
    fun lockOf(scope: AuditScope, holderDiscordId: Long, productId: Long): List<License> = scope.tx.run {
        LicenseTable.selectAll()
            .where { (LicenseTable.holderDiscordId eq holderDiscordId) and (LicenseTable.productId eq productId) }
            .orderBy(LicenseTable.id, SortOrder.ASC).forUpdate().map { it.toLicense() }
    }

    /** The licenses [holderDiscordId] has, those of [productId] only when it is given, read without locking. */
    fun readOf(tx: JdbcTransaction, holderDiscordId: Long, productId: Long? = null): List<License> = tx.run {
        LicenseTable.selectAll()
            .where {
                (LicenseTable.holderDiscordId eq holderDiscordId) and
                    (if (productId == null) Op.TRUE else LicenseTable.productId eq productId)
            }
            .orderBy(LicenseTable.id, SortOrder.ASC).map { it.toLicense() }
    }

    /** The licenses with the given [ids], read without locking. */
    fun read(tx: JdbcTransaction, ids: Collection<Long>): List<License> = tx.run {
        if (ids.isEmpty()) return@run emptyList()
        LicenseTable.selectAll().where { (LicenseTable.id inList ids) and LicenseTable.holderDiscordId.isNotNull() }
            .orderBy(LicenseTable.id, SortOrder.ASC).map { it.toLicense() }
    }

    suspend fun licensesOf(discordUserId: Long): List<License> = database.transaction {
        LicenseTable.selectAll().where { LicenseTable.holderDiscordId eq discordUserId }
            .orderBy(LicenseTable.id, SortOrder.ASC).map { it.toLicense() }
    }

    /** Every license whatever its status, read inside the caller's transaction so the reconciler sees one consistent state. */
    fun all(tx: JdbcTransaction): List<License> = tx.run {
        LicenseTable.selectAll().where { LicenseTable.holderDiscordId.isNotNull() }
            .orderBy(LicenseTable.id, SortOrder.ASC).map { it.toLicense() }
    }

    /** The licenses [userId] holds and those in [sharedLicenseIds], whatever their status; the rest are not read. */
    fun relevantTo(tx: JdbcTransaction, userId: Long, sharedLicenseIds: Collection<Long>): List<License> = tx.run {
        LicenseTable.selectAll()
            .where {
                (LicenseTable.holderDiscordId eq userId) or
                    ((LicenseTable.id inList sharedLicenseIds) and LicenseTable.holderDiscordId.isNotNull())
            }
            .orderBy(LicenseTable.id, SortOrder.ASC).map { it.toLicense() }
    }

    /** Every license that gives its holder a product at [now], for the reconciler. */
    suspend fun allGranting(now: Instant = Instant.now()): List<License> = database.transaction {
        LicenseTable.selectAll()
            .where { granting(now) and LicenseTable.holderDiscordId.isNotNull() }
            .orderBy(LicenseTable.id, SortOrder.ASC).map { it.toLicense() }
    }

    /**
     * Up to [limit] licenses after [cursor] in [sort] order, erased holders included, read without locking; [now] decides
     * the state filter. The cursor must be of [sort]'s kind.
     */
    fun page(
        tx: JdbcTransaction,
        filter: LicenseFilter,
        sort: LicenseSort,
        cursor: LicenseCursor?,
        limit: Int,
        now: Instant,
    ): List<ListedLicense> = tx.run {
        require(limit > 0) { "limit must be positive: $limit" }
        val rows = ArrayList<ListedLicense>(limit)
        for (query in pageQueries(filter, sort, cursor, now)) {
            val remaining = limit - rows.size
            if (remaining <= 0) break
            query.limit(remaining).mapTo(rows) { it.toListed() }
        }
        rows
    }

    /** The reads [page] runs one after the other, each capped at the page size by the caller; the expiry sort needs two. */
    internal fun pageQueries(filter: LicenseFilter, sort: LicenseSort, cursor: LicenseCursor?, now: Instant): List<Query> {
        val base = listOfNotNull(
            filter.productId?.let { LicenseTable.productId eq it },
            filter.holderDiscordId?.let { LicenseTable.holderDiscordId eq it },
            filter.expiresBefore?.let { LicenseTable.expiresAt less it.atOffset(ZoneOffset.UTC) },
            filter.state?.let { stateTerm(it, now) },
        )
        fun select(vararg more: Op<Boolean>) = LicenseTable.selectAll().where { (base + more).reduceOrNull { all, next -> all and next } ?: Op.TRUE }
        return when (sort) {
            LicenseSort.NEWEST -> {
                require(cursor == null || cursor is LicenseCursor.Newest) { "A newest-first page needs a newest cursor: $cursor" }
                val after = (cursor as LicenseCursor.Newest?)?.let { LicenseTable.id less it.id } ?: Op.TRUE
                listOf(select(after).orderBy(LicenseTable.id, SortOrder.DESC))
            }
            LicenseSort.EXPIRY -> {
                require(cursor == null || cursor is LicenseCursor.Expiry) { "An expiry page needs an expiry cursor: $cursor" }
                val last = cursor as LicenseCursor.Expiry?
                val queries = ArrayList<Query>(2)
                val lastExpiry = last?.expiresAt
                // An undated license is never expired and never before a date; asking for one would walk an index to its end.
                val canBeUndated = filter.expiresBefore == null && filter.state != LicenseState.EXPIRED
                if (last != null && lastExpiry == null) {
                    if (canBeUndated) queries += select(LicenseTable.expiresAt.isNull(), LicenseTable.id greater last.id).orderBy(LicenseTable.id, SortOrder.ASC)
                    return queries
                }
                val dated = if (last == null || lastExpiry == null) Op.TRUE else AfterExpiry(lastExpiry.atOffset(ZoneOffset.UTC), last.id)
                // Redundant beside the state term, but a plain range lets the walk start at now instead of at the oldest expiry.
                val unlapsed = if (filter.state == LicenseState.ACTIVE) LicenseTable.expiresAt greater now.atOffset(ZoneOffset.UTC) else Op.TRUE
                queries += select(LicenseTable.expiresAt.isNotNull(), unlapsed, dated)
                    .orderBy(LicenseTable.expiresAt to SortOrder.ASC, LicenseTable.id to SortOrder.ASC)
                if (canBeUndated) queries += select(LicenseTable.expiresAt.isNull()).orderBy(LicenseTable.id, SortOrder.ASC)
                queries
            }
        }
    }

    /** What the reconciler grants at [now], whoever holds it; the state filter's ACTIVE is this same term. */
    private fun granting(now: Instant): Op<Boolean> {
        val at = now.atOffset(ZoneOffset.UTC)
        return (LicenseTable.status eq LicenseStatus.ACTIVE.name) and
            (LicenseTable.staffSuspended eq false) and
            (LicenseTable.expiresAt.isNull() or (LicenseTable.expiresAt greater at))
    }

    private fun stateTerm(state: LicenseState, now: Instant): Op<Boolean> = when (state) {
        LicenseState.ACTIVE -> granting(now)
        LicenseState.SUSPENDED -> (LicenseTable.status eq LicenseStatus.ACTIVE.name) and (LicenseTable.staffSuspended eq true)
        LicenseState.EXPIRED ->
            (LicenseTable.status eq LicenseStatus.ACTIVE.name) and (LicenseTable.staffSuspended eq false) and
                (LicenseTable.expiresAt lessEq now.atOffset(ZoneOffset.UTC))
        LicenseState.REVOKED -> LicenseTable.status eq LicenseStatus.REVOKED.name
        LicenseState.REFUNDED -> LicenseTable.status eq LicenseStatus.REFUNDED.name
    }

    private fun change(
        scope: AuditScope,
        id: Long,
        action: AuditAction,
        current: (License) -> Map<String, String?>,
        next: Map<String, String?>,
        set: (UpdateStatement) -> Unit,
    ): LicenseChange = scope.tx.run {
        val license = lock(scope, id)
        if (license == null) {
            scope.noChange()
            return@run LicenseChange.Missing
        }
        val before = current(license)
        if (before == next) {
            scope.noChange()
            return@run LicenseChange.Unchanged(license)
        }
        LicenseTable.update({ LicenseTable.id eq id }) {
            set(it)
            it[updatedAt] = CurrentTimestampWithTimeZone
        }
        scope.record(action, target(id), Snapshot(before), Snapshot(next), affected = license.holderDiscordId)
        reconcileAfterCommit(scope, license.holderDiscordId)
        LicenseChange.Changed(checkNotNull(find(id)) { "License $id vanished inside its own transaction" })
    }

    private fun find(id: Long): License? =
        LicenseTable.selectAll().where { LicenseTable.id eq id }.singleOrNull()?.toLicense()

    private fun reconcileAfterCommit(scope: AuditScope, holderDiscordId: Long) {
        scope.afterCommit { trigger.enqueue(holderDiscordId) }
    }

    private fun target(id: Long) = AuditTarget(AuditTargetKind.LICENSE, id)

    private fun ResultRow.toListed() = ListedLicense(
        id = this[LicenseTable.id],
        productId = this[LicenseTable.productId],
        holderDiscordId = this[LicenseTable.holderDiscordId],
        source = LicenseSource.valueOf(this[LicenseTable.origin]),
        status = LicenseStatus.valueOf(this[LicenseTable.status]),
        expiresAt = this[LicenseTable.expiresAt]?.toInstant(),
        staffSuspended = this[LicenseTable.staffSuspended],
    )

    private fun ResultRow.toLicense() = License(
        id = this[LicenseTable.id],
        productId = this[LicenseTable.productId],
        holderDiscordId = checkNotNull(this[LicenseTable.holderDiscordId]),
        source = LicenseSource.valueOf(this[LicenseTable.origin]),
        status = LicenseStatus.valueOf(this[LicenseTable.status]),
        expiresAt = this[LicenseTable.expiresAt]?.toInstant(),
        staffSuspended = this[LicenseTable.staffSuspended],
    )

    private companion object {
        val CREATE = AuditAction("license.create")
        val SET_STATUS = AuditAction("license.set_status")
        val SET_STAFF_SUSPENDED = AuditAction("license.set_staff_suspended")
        val SET_EXPIRY = AuditAction("license.set_expiry")
        val REVOKE = AuditAction("license.revoke")
    }
}
