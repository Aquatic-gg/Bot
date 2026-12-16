package gg.aquatic.bot.audit

import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.product.ProductTable
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.alias
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.selectAll

/** Read side of the audit table. There is no write or delete here on purpose. */
class AuditLog(private val database: Database) {
    /** The newest [limit] entries about [target], oldest first. */
    suspend fun history(target: AuditTarget, limit: Int = DEFAULT_LIMIT): List<AuditEntry> = page(target, limit).entries

    /** Entries about the user's subject plus entries that affected them; an unknown user has none and gets no subject. */
    suspend fun historyOfUser(discordUserId: Long, limit: Int = DEFAULT_LIMIT): List<AuditEntry> =
        pageOfUser(discordUserId, limit).entries

    /** Like [history], with the count of older entries that did not fit in [limit]. */
    suspend fun page(target: AuditTarget, limit: Int = DEFAULT_LIMIT): AuditPage = database.transaction {
        query(limit) { (AuditTable.targetKind eq target.kind.name) and (AuditTable.targetId eq target.id) }
    }

    /** Like [historyOfUser], with the count of older entries that did not fit in [limit]. */
    suspend fun pageOfUser(discordUserId: Long, limit: Int = DEFAULT_LIMIT): AuditPage = database.transaction {
        val subject = Subjects.existing(this, discordUserId)
        if (subject == null) {
            AuditPage(emptyList(), 0)
        } else {
            query(limit) {
                ((AuditTable.targetKind eq AuditTargetKind.USER.name) and (AuditTable.targetId eq subject)) or
                    (AuditTable.affectedSubject eq subject)
            }
        }
    }

    /**
     * One keyset page of the entries matching [filter], newest first: the [limit] newest with an id below [before] (none
     * means from the newest). The page costs at most [limit] + 1 rows and no count, and it stays stable while entries are
     * appended or purged. A member or product search runs on the target and affected-subject indexes; a search by actor
     * alone has no index, so it is page-bounded, not indexed: it walks the table backwards by id until [limit] rows
     * match. An unknown member or actor has no entries and gets no subject.
     */
    suspend fun search(filter: AuditFilter, limit: Int, before: Long? = null): AuditSlice =
        searchWithSubjects(filter, limit, before, null).first

    internal suspend fun searchWithSubjects(
        filter: AuditFilter,
        limit: Int,
        before: Long?,
        staffId: Long?,
    ): Pair<AuditSlice, AccessSubjects> = database.transaction {
        require(limit in 1..MAX_PAGE) { "limit must be 1..$MAX_PAGE: $limit" }
        val conditions = mutableListOf<Op<Boolean>>()
        val subjects = AccessSubjects.read(this, staffId, filter.userId)
        if (filter.userId != null) {
            val affected = subjects.affected ?: return@transaction AuditSlice.EMPTY to subjects
            conditions += ((AuditTable.targetKind eq AuditTargetKind.USER.name) and (AuditTable.targetId eq affected)) or
                (AuditTable.affectedSubject eq affected)
        }
        if (filter.productId != null) {
            conditions += (AuditTable.targetKind eq AuditTargetKind.PRODUCT.name) and (AuditTable.targetId eq filter.productId)
        }
        if (filter.actorId != null) {
            val subject = Subjects.existing(this, filter.actorId) ?: return@transaction AuditSlice.EMPTY to subjects
            conditions += AuditTable.actorSubject eq subject
        }
        if (before != null) conditions += AuditTable.id less before

        val staff = SubjectTable.alias("staff")
        val rows = AuditTable
            .join(staff, JoinType.LEFT, AuditTable.actorSubject, staff[SubjectTable.id])
            .selectAll()
            .where(conditions.reduce { all, next -> all and next })
            .orderBy(AuditTable.id, SortOrder.DESC)
            .limit(limit + 1)
            .map { row -> row.toEntry(row[staff[SubjectTable.discordUserId]]) }
        val entries = rows.take(limit)
        AuditSlice(
            entries = entries,
            targetUsers = targetUsers(entries),
            productSlugs = productSlugs(entries),
            nextBefore = if (rows.size > limit) entries.last().id else null,
        ) to subjects
    }

    private fun JdbcTransaction.targetUsers(entries: List<AuditEntry>): Map<Long, Long?> {
        val ids = entries.filter { it.target.kind == AuditTargetKind.USER }.map { it.target.id }.toSet()
        if (ids.isEmpty()) return emptyMap()
        return SubjectTable.selectAll().where { SubjectTable.id inList ids }.associate { it[SubjectTable.id] to it[SubjectTable.discordUserId] }
    }

    private fun JdbcTransaction.productSlugs(entries: List<AuditEntry>): Map<Long, String> {
        val ids = entries.filter { it.target.kind == AuditTargetKind.PRODUCT }.map { it.target.id }.toSet()
        if (ids.isEmpty()) return emptyMap()
        return ProductTable.selectAll().where { ProductTable.id inList ids }.associate { it[ProductTable.id] to it[ProductTable.slug] }
    }

    private fun JdbcTransaction.query(limit: Int, where: () -> Op<Boolean>): AuditPage {
        require(limit in 1..MAX_LIMIT) { "limit must be 1..$MAX_LIMIT: $limit" }
        val staff = SubjectTable.alias("staff")
        val entries = AuditTable
            .join(staff, JoinType.LEFT, AuditTable.actorSubject, staff[SubjectTable.id])
            .selectAll()
            .where(where())
            .orderBy(AuditTable.id, SortOrder.DESC)
            .limit(limit)
            .map { row -> row.toEntry(row[staff[SubjectTable.discordUserId]]) }
            .reversed()
        val total = AuditTable.selectAll().where(where()).count()
        return AuditPage.of(entries, total)
    }

    private fun ResultRow.toEntry(staffDiscordId: Long?) = AuditEntry(
        id = this[AuditTable.id],
        occurredAt = this[AuditTable.occurredAt],
        actor = this[AuditTable.actorSource]?.let { Actor.System(it) } ?: staffDiscordId?.let { Actor.Staff(it) },
        action = AuditAction(this[AuditTable.action]),
        target = AuditTarget(AuditTargetKind.valueOf(this[AuditTable.targetKind]), this[AuditTable.targetId]),
        affectedSubject = this[AuditTable.affectedSubject],
        reason = this[AuditTable.reason],
        before = this[AuditTable.beforeState]?.let(Snapshot::fromJson),
        after = this[AuditTable.afterState]?.let(Snapshot::fromJson),
    )

    companion object {
        private const val DEFAULT_LIMIT = 25
        private const val MAX_LIMIT = 500

        /** The most entries one search page holds. */
        const val MAX_PAGE = 50
    }
}
