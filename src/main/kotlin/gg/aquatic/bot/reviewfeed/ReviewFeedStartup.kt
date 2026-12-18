package gg.aquatic.bot.reviewfeed

import gg.aquatic.bot.config.ReviewFeedEnvConfig

/**
 * What the review job does: collecting the marketplace reviews needs the BuiltByBit token, mirroring them into Discord needs
 * the feed channel as well. It says why a part stays off.
 */
sealed interface ReviewFeedStartup {
    /** Collect and mirror into [channelId]. */
    data class On(val channelId: Long) : ReviewFeedStartup

    /** Collect only; [reason] is the one line logged at start. */
    data class Collect(val reason: String) : ReviewFeedStartup

    /** Neither; [reason] is the one line logged at start. */
    data class Off(val reason: String) : ReviewFeedStartup

    companion object {
        const val NO_CHANNEL = "Review feed disabled: ${ReviewFeedEnvConfig.REVIEW_FEED_CHANNEL_ID} is not set; reviews are still collected"
        const val NEEDS_TOKEN = "Review collection and feed disabled: they need BUILTBYBIT_API_TOKEN"

        fun decide(channelId: Long?, hasToken: Boolean): ReviewFeedStartup = when {
            !hasToken -> Off(NEEDS_TOKEN)
            channelId == null -> Collect(NO_CHANNEL)
            else -> On(channelId)
        }
    }
}
