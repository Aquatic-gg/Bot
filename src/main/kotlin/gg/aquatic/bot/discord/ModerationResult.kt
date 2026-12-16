package gg.aquatic.bot.discord

sealed interface ModerationResult {
    data object Applied : ModerationResult

    /** The timeout update failed or could not be confirmed. [reason] is for the staff member. */
    data class Denied(val reason: String) : ModerationResult
}
