package gg.aquatic.bot.reviews.store

import gg.aquatic.bot.audit.SubjectTable
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.javatime.CurrentTimestampWithTimeZone
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

internal object ReviewTable : Table("reviews") {
    val id = long("id").autoIncrement()
    val importHash = char("import_hash", 64)
    val rating = short("rating").nullable()
    val body = text("body").nullable()
    val authorName = varchar("author_name", 64).nullable()
    val reviewedAt = timestampWithTimeZone("reviewed_at").nullable()
    val sortAt = timestampWithTimeZone("sort_at")
    val state = varchar("state", 16).default("VISIBLE")
    val moderatedAt = timestampWithTimeZone("moderated_at").nullable()
    val moderatedBy = long("moderated_by").references(SubjectTable.id).nullable()
    val moderationReason = varchar("moderation_reason", 500).nullable()
    val firstSeenAt = timestampWithTimeZone("first_seen_at").defaultExpression(CurrentTimestampWithTimeZone)
    val updatedAt = timestampWithTimeZone("updated_at").defaultExpression(CurrentTimestampWithTimeZone)

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex("reviews_import_hash", importHash)
        index("reviews_state_sort", false, state, sortAt, id)
    }
}
