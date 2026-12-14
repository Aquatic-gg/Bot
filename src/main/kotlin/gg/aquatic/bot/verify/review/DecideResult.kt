package gg.aquatic.bot.verify.review

/** What a staff decision on a review did. Anything but [Approved] and [Denied] changed nothing. */
sealed interface DecideResult {
    /** [licenseId] is the license the approval created, or the one the member already held when [alreadyHeld]. */
    data class Approved(val licenseId: Long?, val alreadyHeld: Boolean) : DecideResult

    data object Denied : DecideResult

    data object NotStaff : DecideResult

    data object SelfDecision : DecideResult

    data object Missing : DecideResult

    data object AlreadyDecided : DecideResult

    data object Blacklisted : DecideResult

    /** Another member holds the payment, so it cannot be approved for this one. */
    data object ClaimedByOther : DecideResult

    data object UnknownProduct : DecideResult
}
