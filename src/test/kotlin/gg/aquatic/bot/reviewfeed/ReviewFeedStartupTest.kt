package gg.aquatic.bot.reviewfeed

import kotlin.test.Test
import kotlin.test.assertEquals

class ReviewFeedStartupTest {
    @Test
    fun `without a channel the feed is off and names the channel variable, token or not`() {
        for (hasToken in listOf(true, false)) {
            assertEquals(
                ReviewFeedStartup.Off("Review feed disabled: REVIEW_FEED_CHANNEL_ID is not set"),
                ReviewFeedStartup.decide(null, hasToken),
            )
        }
    }

    @Test
    fun `a channel without the token leaves the feed off and names the token`() {
        assertEquals(
            ReviewFeedStartup.Off("Review feed disabled: it needs BUILTBYBIT_API_TOKEN"),
            ReviewFeedStartup.decide(42L, hasToken = false),
        )
    }

    @Test
    fun `a channel and the token start the feed on that channel`() {
        assertEquals(ReviewFeedStartup.On(42L), ReviewFeedStartup.decide(42L, hasToken = true))
    }
}
