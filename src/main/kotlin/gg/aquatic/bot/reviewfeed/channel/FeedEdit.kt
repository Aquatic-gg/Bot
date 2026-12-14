package gg.aquatic.bot.reviewfeed.channel

sealed interface FeedEdit {
    data object Edited : FeedEdit

    /** The message no longer exists; staff deleted it, so the caller does not post it again. */
    data object Missing : FeedEdit
}
