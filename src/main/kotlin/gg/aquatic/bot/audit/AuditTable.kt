package gg.aquatic.bot.audit

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.javatime.CurrentTimestampWithTimeZone
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

internal object AuditTable : Table("audit_log") {
    val id = long("id").autoIncrement()
    val occurredAt = timestampWithTimeZone("occurred_at").defaultExpression(CurrentTimestampWithTimeZone)
    val actorKind = varchar("actor_kind", 8)
    val actorSubject = long("actor_subject").references(SubjectTable.id).nullable()
    val actorSource = varchar("actor_source", 40).nullable()
    val action = varchar("action", 80)
    val targetKind = varchar("target_kind", 16)
    val targetId = long("target_id")
    val affectedSubject = long("affected_subject").references(SubjectTable.id).nullable()
    val reason = varchar("reason", 500)
    val beforeState = text("before_state").nullable()
    val afterState = text("after_state").nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        index("audit_log_target", false, targetKind, targetId, id)
        index("audit_log_affected", false, affectedSubject, id)
    }
}
