package gg.aquatic.bot.subuser

/** What inviting a subuser came to. Only [Invited] stores anything. */
sealed interface InviteResult {
    /** The invitation was stored and, as [SubuserService.invite] returns it, its message delivered. */
    data class Invited(val grantId: Long, val productName: String) : InviteResult

    /** The invitation was stored and stays open, but Discord did not answer in time, so the message may still arrive. */
    data class DeliveryUnconfirmed(val grantId: Long, val productName: String) : InviteResult

    /** The invitation was stored, but the member cannot be reached by private message, so it was ended. */
    data class Undeliverable(val productName: String) : InviteResult

    /** The caller has no license of the product that gives access (or the product does not exist). */
    data object NotHolder : InviteResult

    data object SelfInvite : InviteResult

    /** The product has no subuser role or a limit of zero. */
    data object Disabled : InviteResult

    data object InviteeIsHolder : InviteResult

    data object InviteeBlocked : InviteResult

    data object AlreadyInvited : InviteResult

    data object AlreadySubuser : InviteResult

    data class LimitReached(val limit: Int) : InviteResult
}
