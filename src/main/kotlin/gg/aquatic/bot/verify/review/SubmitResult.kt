package gg.aquatic.bot.verify.review

/** What became of a member's manual review request. None of the refusals carries another member's data. */
sealed interface SubmitResult {
    data class Submitted(val reviewId: Long) : SubmitResult

    data object UnknownProduct : SubmitResult

    data object ErasureInProgress : SubmitResult

    data object Blacklisted : SubmitResult

    /** The payment belongs to another member; staff were flagged. */
    data object ClaimedByOther : SubmitResult

    /** The payment already gave the member their own license. */
    data object AlreadyYours : SubmitResult

    data object TooManyPending : SubmitResult

    data object AlreadyPending : SubmitResult

    /** The review could not be delivered to staff and was discarded; the member may try again. */
    data object StaffUnreachable : SubmitResult
}
