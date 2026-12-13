package gg.aquatic.bot.discord

/** How a direct message ended. [Closed] is the member's own choice (DMs off or bot blocked), so it is not an error. */
sealed interface DirectMessageResult {
    data object Sent : DirectMessageResult

    data object Closed : DirectMessageResult

    /** [timedOut]: Discord did not answer in time, so the message may still arrive; otherwise it did not and will not. */
    data class Failed(val reason: String, val timedOut: Boolean = false) : DirectMessageResult
}
