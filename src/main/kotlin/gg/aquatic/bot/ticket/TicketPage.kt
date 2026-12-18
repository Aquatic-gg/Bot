package gg.aquatic.bot.ticket

import gg.aquatic.bot.lookup.UserProfile
import java.time.Instant

/** One page of the staff queue, newest first; [nextBefore] is the id to continue below, null on the last page. */
data class TicketPage(val tickets: List<Entry>, val nextBefore: Long?) {
    /** A member as the queue shows them: [userId] is null for an erased member, [displayName] when it is resolvable now. */
    data class Member(val userId: Long?, val displayName: String?)

    /** [assignee] is null while unclaimed; a claimed ticket whose claimer was erased has a [Member] with a null [Member.userId]. */
    data class Entry(
        val id: Long,
        val state: TicketStatus,
        val product: UserProfile.ProductRef,
        val categoryId: Long?,
        val opener: Member,
        val assignee: Member?,
        val openedAt: Instant,
        val lastActivityAt: Instant,
        val threadId: Long?,
    )
}
