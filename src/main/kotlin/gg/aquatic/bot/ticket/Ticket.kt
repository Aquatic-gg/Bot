package gg.aquatic.bot.ticket

import java.time.Instant

/**
 * One support ticket. People are subject ids; [openerDiscordId] is read through the subject and is null once the
 * Discord id has been erased.
 */
data class Ticket(
    val id: Long,
    val openerSubject: Long,
    val openerDiscordId: Long?,
    val productId: Long,
    val threadId: Long?,
    val status: TicketStatus,
    val priority: TicketPriority,
    val licenseInactive: Boolean,
    val mcVersion: String,
    val serverSoftware: String,
    val pluginVersion: String,
    val logLink: String?,
    val openedAt: Instant,
    val lastActivityAt: Instant,
    val warnedAt: Instant?,
    val claimedBySubject: Long?,
    val claimedAt: Instant?,
    val firstStaffReplyAt: Instant?,
    val closedAt: Instant?,
    val closedBySubject: Long?,
    val closeKind: CloseKind?,
    val transcriptState: TranscriptState,
    val rating: Int?,
)
