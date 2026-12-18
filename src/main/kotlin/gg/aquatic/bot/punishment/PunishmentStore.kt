package gg.aquatic.bot.punishment

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditAction
import gg.aquatic.bot.audit.AuditScope
import gg.aquatic.bot.audit.AuditTable
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.audit.Snapshot
import gg.aquatic.bot.audit.SubjectTable
import gg.aquatic.bot.license.AccessPolicyStore
import gg.aquatic.bot.license.License
import gg.aquatic.bot.license.LicenseStore
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.product.ProductTable
import gg.aquatic.bot.reconcile.AccessBlock
import gg.aquatic.bot.reconcile.AccessBlocks
import gg.aquatic.bot.subuser.SubuserGrantStore
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.VarCharColumnType
import org.jetbrains.exposed.v1.core.alias
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.Query
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/**
 * The persisted punishments. As [AccessBlocks] it answers from the transaction it is called in: an active LICENSE_SUSPEND
 * or BLACKLIST withholds the user's roles, and the reconciler withholds the subusers' through the holder's block. A
 * punishment is active until staff pardon it or its expiry passes; the sweep then only has to ask for a reconcile, the
 * block is gone by itself.
 *
 * Each change is one audited write against the target user, followed after commit by the reconcile of the user and of
 * the subusers the change reaches, so no role change depends on a manual step.
 */
class PunishmentStore(
    private val database: Database,
    private val audited: AuditedTransactions,
    private val cascade: PunishmentCascade,
    private val grants: SubuserGrantStore,
    private val licenses: LicenseStore,
    private val policies: AccessPolicyStore,
    private val clock: Clock,
) : AccessBlocks, Blacklist, BlacklistLookup {
    override fun all(): List<AccessBlock> {
        val now = clock.instant()
        return PunishmentTable.selectAll()
            .where { PunishmentTable.type.inList(WITHHOLDING) and active(now) }
            .mapNotNull { row -> PunishmentType.valueOf(row[PunishmentTable.type]).block(row[PunishmentTable.userDiscordId], row[PunishmentTable.productId]) }
    }

    override fun of(userIds: Collection<Long>): List<AccessBlock> {
        if (userIds.isEmpty()) return emptyList()
        val now = clock.instant()
        return PunishmentTable.selectAll()
            .where { PunishmentTable.type.inList(WITHHOLDING) and active(now) and (PunishmentTable.userDiscordId inList userIds) }
            .mapNotNull { row -> PunishmentType.valueOf(row[PunishmentTable.type]).block(row[PunishmentTable.userDiscordId], row[PunishmentTable.productId]) }
    }

    /**
     * The active punishment of [type] on [userId] that covers [productId] (a global one always does), or the global one
     * when [productId] is null.
     */
    suspend fun activeOf(userId: Long, productId: Long?, type: PunishmentType): Punishment? = database.transaction {
        PunishmentTable.selectAll()
            .where { activeFor(userId, productId, type) }
            .orderBy(PunishmentTable.id)
            .firstOrNull()
            ?.toPunishment()
    }

    /** Discord has one timeout per member, shared by global and product mutes. */
    internal suspend fun remainingMute(userId: Long): Duration? {
        val until = database.transaction {
            PunishmentTable.select(PunishmentTable.expiresAt)
                .where {
                    (PunishmentTable.userDiscordId eq userId) and (PunishmentTable.type eq PunishmentType.MUTE.name) and
                        PunishmentTable.endedAt.isNull() and (PunishmentTable.expiresAt greater clock.instant().atOffset(ZoneOffset.UTC))
                }
                .orderBy(PunishmentTable.expiresAt to SortOrder.DESC)
                .limit(1)
                .singleOrNull()?.get(PunishmentTable.expiresAt)?.toInstant()
        } ?: return null
        return Duration.between(clock.instant(), until).takeIf { it > Duration.ZERO }
    }

    /** Every punishment of [userId] that is active now, global and per product, oldest first; for the transaction the caller reads in. */
    fun activeOf(tx: JdbcTransaction, userId: Long): List<Punishment> = tx.run {
        PunishmentTable.selectAll()
            .where { (PunishmentTable.userDiscordId eq userId) and active(clock.instant()) }
            .orderBy(PunishmentTable.id)
            .map { it.toPunishment() }
    }

    /** Up to [limit] punishments active now, newest first, those with an id below [before] when it is given; the same term as the /punish duplicate check. */
    fun activePage(tx: JdbcTransaction, before: Long?, limit: Int): List<ActivePunishment> = tx.run {
        require(limit > 0) { "limit must be positive: $limit" }
        activePageQuery(before).limit(limit).map { ActivePunishment(it.toPunishment(), it[PunishmentTable.erasedSubject]) }
    }

    internal fun activePageQuery(before: Long?): Query =
        PunishmentTable.selectAll()
            .where { active(clock.instant()) and (if (before == null) Op.TRUE else PunishmentTable.id less before) }
            .orderBy(PunishmentTable.id, SortOrder.DESC)

    /**
     * The reason and issuer of each of [punishments] that still has its `punishment.create` entry, by punishment id, in
     * one read of the audit log however many there are. A purged entry leaves the punishment out of the map.
     */
    fun createEntries(tx: JdbcTransaction, punishments: Collection<ActivePunishment>): Map<Long, PunishmentIssue> = tx.run {
        if (punishments.isEmpty()) return@run emptyMap()
        val live = punishments.filter { it.erasedSubject == null }.map { it.punishment.userId }.toSet()
        val subjectOfMember = if (live.isEmpty()) emptyMap() else {
            SubjectTable.selectAll().where { SubjectTable.discordUserId inList live }
                .associate { checkNotNull(it[SubjectTable.discordUserId]) to it[SubjectTable.id] }
        }
        val wanted = punishments.mapNotNull { p ->
            (p.erasedSubject ?: subjectOfMember[p.punishment.userId])?.let { p.punishment.id to it }
        }.toMap()
        if (wanted.isEmpty()) return@run emptyMap()
        val ids = wanted.keys.map { it.toString() }.toSet()
        val staff = SubjectTable.alias("staff")
        val issues = HashMap<Long, PunishmentIssue>()
        AuditTable
            .join(staff, JoinType.LEFT, AuditTable.actorSubject, staff[SubjectTable.id])
            .selectAll()
            .where {
                (AuditTable.targetKind eq AuditTargetKind.USER.name) and (AuditTable.targetId inList wanted.values.toSet()) and
                    (AuditTable.action eq CREATE.value)
            }
            .orderBy(AuditTable.id, SortOrder.DESC)
            .forEach { row ->
                val created = row[AuditTable.afterState]?.let(Snapshot::fromJson)?.values?.get("id")
                if (created == null || created !in ids) return@forEach
                val id = created.toLong()
                if (id in issues || wanted[id] != row[AuditTable.targetId]) return@forEach
                val actor = row[AuditTable.actorSource]?.let { Actor.System(it) }
                    ?: row[staff[SubjectTable.discordUserId]]?.let { Actor.Staff(it) }
                issues[id] = PunishmentIssue(row[AuditTable.reason], actor)
            }
        issues
    }

    /**
     * The newest [limit] punishments of [userId], ended or not, newest first, with how many exist in total. The only
     * user-id index is the partial one over open punishments, so ended rows are found by scanning the table; the page and
     * the count both pay that scan, which stays cheap while the table holds what staff impose by hand.
     */
    fun historyOf(tx: JdbcTransaction, userId: Long, limit: Int): Pair<List<Punishment>, Long> = tx.run {
        require(limit > 0) { "limit must be positive: $limit" }
        val rows = PunishmentTable.selectAll()
            .where { PunishmentTable.userDiscordId eq userId }
            .orderBy(PunishmentTable.id, SortOrder.DESC)
            .limit(limit)
            .map { it.toPunishment() }
        val total = PunishmentTable.selectAll().where { PunishmentTable.userDiscordId eq userId }.count()
        rows to total
    }

    override suspend fun blocks(userId: Long, productId: Long?): Boolean = database.transaction {
        val scope = if (productId == null) Op.TRUE else PunishmentTable.productId.isNull() or (PunishmentTable.productId eq productId)
        PunishmentTable.selectAll()
            .where { (PunishmentTable.userDiscordId eq userId) and (PunishmentTable.type eq PunishmentType.BLACKLIST.name) and active(clock.instant()) and scope }
            .any()
    }

    override suspend fun blocks(payment: PaymentRef): Boolean = database.transaction { paymentKnown(payment) }

    override fun blacklisted(userId: Long, productId: Long): Boolean =
        PunishmentTable.selectAll().where { activeFor(userId, productId, PunishmentType.BLACKLIST) }.any()

    /** Keep the member lock through ticket insertion so a ban cannot commit between the check and the write. */
    internal fun ticketBanned(tx: JdbcTransaction, userId: Long, productId: Long): Boolean {
        serialise(tx, userKey(userId))
        return PunishmentTable.selectAll().where { activeFor(userId, productId, PunishmentType.TICKET_BAN) }.any()
    }

    /**
     * Records the punishment, with [newPaymentOnly] only when its payment is not blacklisted yet. A BLACKLIST also ends the
     * user's pending subuser invitations. Mutes are recorded here; setting the Discord timeout is the caller's step after
     * this has committed.
     */
    suspend fun create(actor: Actor, reason: Reason, request: PunishmentRequest, newPaymentOnly: Boolean = false): PunishResult =
        audited.write(actor, reason) { scope -> add(scope, request, newPaymentOnly) }

    /** Ends the active punishment [punishmentId] before its expiry. */
    suspend fun pardon(actor: Actor, reason: Reason, punishmentId: Long): PunishResult =
        audited.write(actor, reason) { scope ->
            val punishment = lock(scope, punishmentId)
            when {
                punishment == null -> unchanged(scope, PunishResult.NotFound)
                actor is Actor.Staff && actor.discordUserId == punishment.userId -> unchanged(scope, PunishResult.SelfPardon)
                !punishment.activeAt(clock.instant()) -> unchanged(scope, PunishResult.NotActive)
                else -> {
                    val endedAt = clock.instant()
                    val subusers = end(scope, punishment, PunishmentEndKind.PARDONED, PARDON, endedAt)
                    PunishResult.Pardoned(punishment.copy(endedAt = endedAt, endKind = PunishmentEndKind.PARDONED), subusers)
                }
            }
        }

    /** The ids of up to [limit] punishments whose expiry has passed and that nothing has ended yet, oldest expiry first. */
    suspend fun dueLapses(limit: Int): List<Long> = database.transaction {
        PunishmentTable.selectAll()
            .where { PunishmentTable.endedAt.isNull() and (PunishmentTable.expiresAt lessEq clock.instant().atOffset(ZoneOffset.UTC)) }
            .orderBy(PunishmentTable.expiresAt)
            .limit(limit)
            .map { it[PunishmentTable.id] }
    }

    /** Marks [punishmentId] LAPSED under its row lock; false when a pardon got there first or its expiry has not passed. */
    suspend fun lapse(punishmentId: Long): Boolean =
        audited.write(SWEEP_ACTOR, LAPSE_REASON) { scope ->
            val punishment = lock(scope, punishmentId)
            val now = clock.instant()
            if (punishment == null || punishment.endedAt != null || punishment.expiresAt == null || punishment.expiresAt.isAfter(now)) {
                scope.noChange()
                return@write false
            }
            end(scope, punishment, PunishmentEndKind.LAPSED, LAPSE)
            true
        }

    private fun add(scope: AuditScope, request: PunishmentRequest, newPaymentOnly: Boolean): PunishResult {
        val now = clock.instant()
        val payment = request.payment?.takeIf { request.type == PunishmentType.BLACKLIST }
        if (request.productId != null && ProductTable.selectAll().where { ProductTable.id eq request.productId }.empty()) {
            return unchanged(scope, PunishResult.UnknownProduct)
        }
        serialise(scope.tx, userKey(request.userId))
        if (payment != null) serialise(scope.tx, "punishment_payment:${payment.marketplace.name}:${payment.reference}")
        if (newPaymentOnly && payment != null && paymentKnown(payment)) return unchanged(scope, PunishResult.PaymentKnown)
        if (request.type != PunishmentType.WARN) {
            val existing = openOf(request)
            if (existing != null) {
                if (payment == null) return unchanged(scope, PunishResult.AlreadyActive(existing))
                if (!blacklistPayment(payment, existing)) return unchanged(scope, PunishResult.AlreadyActive(existing))
                val subject = erasedSubject(existing) ?: scope.subject(request.userId)
                scope.recordResolved(
                    PAYMENT,
                    AuditTarget(AuditTargetKind.USER, subject),
                    after = Snapshot(mapOf("id" to existing.toString(), "payments" to "1")),
                    affectedId = subject,
                )
                return PunishResult.PaymentAdded(existing)
            }
        }
        val stopped = if (request.type.withholdsAccess) newlyInactive(scope, request, now) else emptyList()
        val expiresAt = request.duration?.let { now.plus(it) }
        val id = PunishmentTable.insert {
            it[userDiscordId] = request.userId
            it[type] = request.type.name
            it[productId] = request.productId
            it[createdAt] = now.atOffset(ZoneOffset.UTC)
            it[PunishmentTable.expiresAt] = expiresAt?.atOffset(ZoneOffset.UTC)
        }[PunishmentTable.id]
        if (payment != null) blacklistPayment(payment, id)
        if (request.type == PunishmentType.BLACKLIST) grants.declinePending(scope, request.userId)
        scope.record(
            CREATE,
            target(scope, request.userId),
            null,
            Snapshot(
                mapOf(
                    "id" to id.toString(),
                    "type" to request.type.name,
                    "product_id" to request.productId?.toString(),
                    "expires_at" to expiresAt?.toString(),
                    "payments" to (if (payment != null) "1" else "0"),
                ),
            ),
            affected = request.userId,
        )
        val subusers = if (request.type.withholdsAccess) cascade.subusersOf(scope.tx, request.userId, request.productId) else emptyList()
        if (request.type.withholdsAccess) {
            scope.afterCommit {
                cascade.reconcile(request.userId, subusers)
                cascade.tell(subusers, "Your shared access was paused: the license behind it is under a staff restriction.")
                cascade.inactive(stopped)
            }
        }
        val punishment = Punishment(id, request.userId, request.type, request.productId, now, expiresAt, null, null)
        return PunishResult.Created(punishment, subusers.size)
    }

    private fun erasedSubject(id: Long): Long? =
        PunishmentTable.selectAll().where { PunishmentTable.id eq id }.single()[PunishmentTable.erasedSubject]

    /** Ends [punishment], drops the payments it blacklisted and, when it withheld access, reconciles whoever gets it back. */
    private fun end(scope: AuditScope, punishment: Punishment, kind: PunishmentEndKind, action: AuditAction, at: Instant = clock.instant()): Int {
        BlacklistedPaymentTable.deleteWhere { BlacklistedPaymentTable.punishmentId eq punishment.id }
        val erased = erasedSubject(punishment.id)
        if (erased == null) {
            PunishmentTable.update({ PunishmentTable.id eq punishment.id }) {
                it[endedAt] = at.atOffset(ZoneOffset.UTC)
                it[endKind] = kind.name
            }
        } else {
            PunishmentTable.deleteWhere { PunishmentTable.id eq punishment.id }
        }
        val subject = erased ?: scope.subject(punishment.userId)
        scope.recordResolved(
            action,
            AuditTarget(AuditTargetKind.USER, subject),
            Snapshot(mapOf("id" to punishment.id.toString(), "type" to punishment.type.name, "product_id" to punishment.productId?.toString())),
            Snapshot(mapOf("end_kind" to kind.name)),
            affectedId = subject,
        )
        if (!punishment.type.withholdsAccess) return 0
        val subusers = cascade.subusersOf(scope.tx, punishment.userId, punishment.productId)
        scope.afterCommit { cascade.reconcile(punishment.userId, subusers) }
        return subusers.size
    }

    /** The licenses the new punishment reaches that grant now and that no active punishment withheld already. */
    private fun newlyInactive(scope: AuditScope, request: PunishmentRequest, now: Instant): List<License> {
        val withheld = PunishmentTable.selectAll()
            .where { (PunishmentTable.userDiscordId eq request.userId) and PunishmentTable.type.inList(WITHHOLDING) and active(now) }
            .map { it[PunishmentTable.productId] }
        if (withheld.any { it == null }) return emptyList()
        return licenses.readOf(scope.tx, request.userId, request.productId)
            .filter { it.productId !in withheld && it.grants(now, policies.of(scope.tx, it.productId).grace) }
    }

    private fun target(scope: AuditScope, userId: Long) = AuditTarget(AuditTargetKind.USER, scope.subject(userId))

    /** Locks [punishmentId]'s user first, as [add] does, so a payment is never attached to a punishment that ends meanwhile. */
    private fun lock(scope: AuditScope, punishmentId: Long): Punishment? {
        val userId = PunishmentTable.selectAll().where { PunishmentTable.id eq punishmentId }.singleOrNull()?.get(PunishmentTable.userDiscordId) ?: return null
        serialise(scope.tx, userKey(userId))
        return PunishmentTable.selectAll().where { PunishmentTable.id eq punishmentId }.forUpdate().singleOrNull()?.toPunishment()
    }

    private fun userKey(userId: Long) = "punishment_user:$userId"

    private fun openOf(request: PunishmentRequest): Long? {
        val product = request.productId?.let { PunishmentTable.productId eq it } ?: PunishmentTable.productId.isNull()
        return PunishmentTable.selectAll()
            .where { (PunishmentTable.userDiscordId eq request.userId) and (PunishmentTable.type eq request.type.name) and active(clock.instant()) and product }
            .firstOrNull()
            ?.get(PunishmentTable.id)
    }

    /** True when the row was stored, false when this payment was already blacklisted. */
    private fun blacklistPayment(payment: PaymentRef, punishmentId: Long): Boolean =
        BlacklistedPaymentTable.insertIgnore {
            it[marketplace] = payment.marketplace.name
            it[paymentRef] = payment.reference
            it[BlacklistedPaymentTable.punishmentId] = punishmentId
        }.insertedCount > 0

    /** Serialises the writers of one [key] until the transaction ends; the user lock is always taken before the payment lock. */
    private fun serialise(tx: JdbcTransaction, key: String) {
        tx.exec("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", listOf(VarCharColumnType(160) to key)) { it.next() }
    }

    private fun paymentKnown(payment: PaymentRef): Boolean =
        BlacklistedPaymentTable.selectAll()
            .where { (BlacklistedPaymentTable.marketplace eq payment.marketplace.name) and (BlacklistedPaymentTable.paymentRef eq payment.reference) }
            .any()

    private fun activeFor(userId: Long, productId: Long?, type: PunishmentType): Op<Boolean> {
        val global = PunishmentTable.productId.isNull()
        val scope = if (productId == null) global else global or (PunishmentTable.productId eq productId)
        return (PunishmentTable.userDiscordId eq userId) and (PunishmentTable.type eq type.name) and active(clock.instant()) and scope
    }

    private fun active(now: Instant): Op<Boolean> =
        PunishmentTable.endedAt.isNull() and (PunishmentTable.expiresAt.isNull() or (PunishmentTable.expiresAt greater now.atOffset(ZoneOffset.UTC)))

    private fun <T> unchanged(scope: AuditScope, result: T): T {
        scope.noChange()
        return result
    }

    private fun ResultRow.toPunishment() = Punishment(
        id = this[PunishmentTable.id],
        userId = this[PunishmentTable.userDiscordId],
        type = PunishmentType.valueOf(this[PunishmentTable.type]),
        productId = this[PunishmentTable.productId],
        createdAt = this[PunishmentTable.createdAt].toInstant(),
        expiresAt = this[PunishmentTable.expiresAt]?.toInstant(),
        endedAt = this[PunishmentTable.endedAt]?.toInstant(),
        endKind = this[PunishmentTable.endKind]?.let(PunishmentEndKind::valueOf),
    )

    private companion object {
        val CREATE = AuditAction("punishment.create")
        val PAYMENT = AuditAction("punishment.payment")
        val PARDON = AuditAction("punishment.pardon")
        val LAPSE = AuditAction("punishment.lapse")
        val SWEEP_ACTOR = Actor.System("punishment-sweep")
        val LAPSE_REASON = checkNotNull(Reason.parse("punishment expired"))
        val WITHHOLDING = PunishmentType.entries.filter { it.withholdsAccess }.map { it.name }
    }
}
