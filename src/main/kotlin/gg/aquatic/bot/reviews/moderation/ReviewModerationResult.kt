package gg.aquatic.bot.reviews.moderation

import gg.aquatic.bot.reviews.Review

/** What a moderation call did to a review. */
sealed interface ReviewModerationResult {
    /** The change was made and audited; [review] is the stored state after it. */
    data class Changed(val review: Review) : ReviewModerationResult

    /** The review was already in the requested state; nothing changed and nothing was recorded. */
    data class Unchanged(val review: Review) : ReviewModerationResult

    /** The review is deleted for good: it can be neither hidden, restored nor deleted again. */
    data object AlreadyDeleted : ReviewModerationResult

    /** A visible marketplace review is hidden first; deleting it would only let the next poll bring it back. */
    data object StillVisible : ReviewModerationResult

    data object NotFound : ReviewModerationResult
}
