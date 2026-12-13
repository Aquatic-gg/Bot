package gg.aquatic.bot.showcase

sealed interface EditResult {
    data object Edited : EditResult

    /** The message no longer exists, so the caller posts the card anew. */
    data object Missing : EditResult
}
