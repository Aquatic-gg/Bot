package gg.aquatic.bot.reviewfeed

import gg.aquatic.bot.config.ReviewFeedEnvConfig

/**
 * Whether the review feed runs: mirroring the marketplace reviews into Discord needs the BuiltByBit token and the feed
 * channel. It says why it stays off.
 */
sealed interface ReviewFeedStartup {
    /** Mirror into [channelId]. */
    data class On(val channelId: Long) : ReviewFeedStartup

    /** No feed; [reason] is the one line logged at start. */
    data class Off(val reason: String) : ReviewFeedStartup

    companion object {
        const val NO_CHANNEL = "Review feed disabled: ${ReviewFeedEnvConfig.REVIEW_FEED_CHANNEL_ID} is not set"
        const val NEEDS_TOKEN = "Review feed disabled: it needs BUILTBYBIT_API_TOKEN"

        fun decide(channelId: Long?, hasToken: Boolean): ReviewFeedStartup = when {
            !hasToken -> Off(NEEDS_TOKEN)
            channelId == null -> Off(NO_CHANNEL)
            else -> On(channelId)
        }
    }
}
