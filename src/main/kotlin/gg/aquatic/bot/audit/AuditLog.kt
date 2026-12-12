package gg.aquatic.bot.audit

import gg.aquatic.bot.persistence.Database
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.alias
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.selectAll

/** Read side of the audit table. There is no write or delete here on purpose. */
class AuditLog(private val database: Database) {
    /** The newest [limit] entries about [target], oldest first. */
    suspend fun history(target: AuditTarget, limit: Int = DEFAULT_LIMIT): List<AuditEntry> = database.transaction {
        query(limit) { (AuditTable.targetKind eq target.kind.name) and (AuditTable.targetId eq target.id) }
    }

    /** Entries about the user's subject plus entries that affected them; an unknown user has none and gets no subject. */
    suspend fun historyOfUser(discordUserId: Long, limit: Int = DEFAULT_LIMIT): List<AuditEntry> = database.transaction {
        val subject = SubjectTable.selectAll().where { SubjectTable.discordUserId eq discordUserId }
            .singleOrNull()?.get(SubjectTable.id)
        if (subject == null) {
            emptyList()
        } else {
            query(limit) {
                ((AuditTable.targetKind eq AuditTargetKind.USER.name) and (AuditTable.targetId eq subject)) or
                    (AuditTable.affectedSubject eq subject)
            }
        }
    }

    private fun JdbcTransaction.query(limit: Int, where: () -> Op<Boolean>): List<AuditEntry> {
        require(limit in 1..MAX_LIMIT) { "limit must be 1..$MAX_LIMIT: $limit" }
        val staff = SubjectTable.alias("staff")
        return AuditTable
            .join(staff, JoinType.LEFT, AuditTable.actorSubject, staff[SubjectTable.id])
            .selectAll()
            .where(where())
            .orderBy(AuditTable.id, SortOrder.DESC)
            .limit(limit)
            .map { row -> row.toEntry(row[staff[SubjectTable.discordUserId]]) }
            .reversed()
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

    private companion object {
        const val DEFAULT_LIMIT = 25
        const val MAX_LIMIT = 500
    }
}
