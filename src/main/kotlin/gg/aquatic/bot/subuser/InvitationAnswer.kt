package gg.aquatic.bot.subuser

/** What a click on Accept or Decline came to. */
sealed interface InvitationAnswer {
    data class Accepted(val productName: String) : InvitationAnswer

    data class Declined(val productName: String) : InvitationAnswer

    /** No such invitation, it belongs to somebody else, or it was already answered or ended. */
    data object Unavailable : InvitationAnswer

    /** The invitation is older than its lifetime; it ends. */
    data object Expired : InvitationAnswer

    /** The license behind the invitation no longer gives access; the invitation ends. */
    data object LicenseInactive : InvitationAnswer

    /** The holder's subuser places are taken; the invitation stays until the holder frees one or it expires. */
    data object LimitReached : InvitationAnswer

    data object Blocked : InvitationAnswer
}
