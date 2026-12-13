package gg.aquatic.bot.punishment

/** The outcome of reading a [PunishStanding]. */
sealed interface StandingLookup {
    data class Found(val standing: PunishStanding) : StandingLookup

    /** Discord knows no user with the target's id. */
    data object UnknownUser : StandingLookup

    /** The invoking staff member is no longer in the server. */
    data object InvokerGone : StandingLookup

    /** Discord could not be asked in time or the bot is not connected. */
    data object Unavailable : StandingLookup
}
