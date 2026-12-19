package gg.aquatic.bot.ticket

import gg.aquatic.bot.audit.SubjectTable
import gg.aquatic.bot.product.ProductTable
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.javatime.CurrentTimestampWithTimeZone
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

internal object TicketTable : Table("tickets") {
    val id = long("id").autoIncrement()
    val openerSubject = long("opener_subject").references(SubjectTable.id)
    val productId = long("product_id").references(ProductTable.id)
    val threadId = long("thread_id").nullable().uniqueIndex()
    val status = varchar("status", 8)
    val priority = varchar("priority", 8)
    val licenseInactive = bool("license_inactive").default(false)
    val mcVersion = varchar("mc_version", 16)
    val serverSoftware = varchar("server_software", 32)
    val pluginVersion = varchar("plugin_version", 32)
    val logLink = varchar("log_link", 200).nullable()
    val openedAt = timestampWithTimeZone("opened_at").defaultExpression(CurrentTimestampWithTimeZone)
    val lastActivityAt = timestampWithTimeZone("last_activity_at").defaultExpression(CurrentTimestampWithTimeZone)
    val warnedAt = timestampWithTimeZone("warned_at").nullable()
    val claimedBySubject = long("claimed_by_subject").references(SubjectTable.id).nullable()
    val claimedAt = timestampWithTimeZone("claimed_at").nullable()
    val firstStaffReplyAt = timestampWithTimeZone("first_staff_reply_at").nullable()
    val closedAt = timestampWithTimeZone("closed_at").nullable()
    val closedBySubject = long("closed_by_subject").references(SubjectTable.id).nullable()
    val closeKind = varchar("close_kind", 16).nullable()
    val transcriptState = varchar("transcript_state", 16).default("NONE")
    val rating = short("rating").nullable()
    val ratedAt = timestampWithTimeZone("rated_at").nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        index("tickets_open_by_opener", false, openerSubject, filterCondition = { status inList listOf("PENDING", "OPEN") })
        index("tickets_opener_newest", false, openerSubject, id)
        index("tickets_activity", false, status, lastActivityAt)
        index("tickets_status_product", false, status, productId, id)
        index("tickets_status_claimer", false, status, claimedBySubject, id)
    }
}
