package gg.aquatic.bot.discord

sealed interface ModerationResult {
    data object Applied : ModerationResult

    /** Discord or the bot's own permissions refused; [reason] is for the staff member. */
    data class Denied(val reason: String) : ModerationResult
}
