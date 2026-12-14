package gg.aquatic.bot.reviewfeed

import gg.aquatic.bot.config.ReviewFeedEnvConfig

/** Whether the review feed starts: it needs both its channel and the BuiltByBit token, and says why when it stays off. */
sealed interface ReviewFeedStartup {
    data class On(val channelId: Long) : ReviewFeedStartup

    /** [reason] is the one line logged at start. */
    data class Off(val reason: String) : ReviewFeedStartup

    companion object {
        const val NEEDS_CHANNEL = "Review feed disabled: ${ReviewFeedEnvConfig.REVIEW_FEED_CHANNEL_ID} is not set"
        const val NEEDS_TOKEN = "Review feed disabled: it needs BUILTBYBIT_API_TOKEN"

        fun decide(channelId: Long?, hasToken: Boolean): ReviewFeedStartup = when {
            channelId == null -> Off(NEEDS_CHANNEL)
            !hasToken -> Off(NEEDS_TOKEN)
            else -> On(channelId)
        }
    }
}
