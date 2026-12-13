package gg.aquatic.bot.pings

/** What a member sees when the menu is opened. */
sealed interface PingMenuState {
    /** [held] is the subset of [choices] the member currently has. */
    data class Open(val choices: List<PingChoice>, val held: Set<Long>) : PingMenuState

    /** No active product has a ping role. */
    data object NoPings : PingMenuState

    data object NotMember : PingMenuState

    /** Discord could not be read. */
    data object Unavailable : PingMenuState
}
