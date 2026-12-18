package gg.aquatic.bot.reviews.moderation

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.reviews.ReviewFilter
import gg.aquatic.bot.reviews.ReviewPage
import gg.aquatic.bot.reviews.store.ReviewCursor
import gg.aquatic.bot.reviews.store.ReviewStore
import gg.aquatic.bot.staff.audit.StaffAuditAction
import gg.aquatic.bot.staff.audit.StaffAuditEvent
import gg.aquatic.bot.staff.audit.StaffAuditOutcome
import gg.aquatic.bot.staff.audit.StaffAuditTrail
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import java.time.Clock

/**
 * The staff review list. The read is recorded as a staff access that names only the kinds of filter used, never their
 * values; a failing trail is logged and does not refuse the read, the contract of [StaffAuditTrail].
 */
class ReviewSearch(
    private val store: ReviewStore,
    private val trail: StaffAuditTrail,
    private val clock: Clock,
) {
    private val logger = LoggerFactory.getLogger(ReviewSearch::class.java)

    /** [path] is the route template the access is recorded under. */
    suspend fun search(actor: Actor.Staff, roleIds: Set<Long>, filter: ReviewFilter, limit: Int, after: ReviewCursor?, path: String): ReviewPage {
        val page = store.adminPage(filter, limit, after)
        val kinds = listOfNotNull(
            "product".takeIf { filter.productId != null },
            "rating".takeIf { filter.rating != null },
            "state".takeIf { filter.state != null },
            "origin".takeIf { filter.origin != null },
        ).joinToString(",")
        try {
            trail.record(
                StaffAuditEvent.of(clock.instant(), actor.discordUserId, roleIds, StaffAuditAction.REVIEW_LIST, StaffAuditOutcome.SUCCEEDED, path, detail = kinds),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger.warn("The staff access {} by {} could not be recorded", StaffAuditAction.REVIEW_LIST.key, actor.discordUserId, failure)
        }
        return page
    }
}
