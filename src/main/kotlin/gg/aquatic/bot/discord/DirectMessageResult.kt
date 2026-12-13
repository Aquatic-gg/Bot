package gg.aquatic.bot.discord

/** How a direct message ended. [Closed] is the member's own choice (DMs off or bot blocked), so it is not an error. */
sealed interface DirectMessageResult {
    data object Sent : DirectMessageResult

    data object Closed : DirectMessageResult

    data class Failed(val reason: String) : DirectMessageResult
}
