package gg.aquatic.bot.subuser

/** What removing a subuser came to. */
sealed interface RemoveResult {
    /** [hadAccess] is false for an invitation withdrawn before it was accepted. */
    data class Removed(val hadAccess: Boolean) : RemoveResult

    data object NotSubuser : RemoveResult

    /** The holder already removed [limit] subusers within the last [windowDays] days. */
    data class QuotaReached(val limit: Int, val windowDays: Int) : RemoveResult
}
