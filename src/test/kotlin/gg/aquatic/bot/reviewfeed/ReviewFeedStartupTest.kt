package gg.aquatic.bot.reviewfeed

import kotlin.test.Test
import kotlin.test.assertEquals

class ReviewFeedStartupTest {
    @Test
    fun `without the token nothing runs and the token is named, channel or not`() {
        for (channel in listOf(null, 42L)) {
            assertEquals(
                ReviewFeedStartup.Off("Review collection and feed disabled: they need BUILTBYBIT_API_TOKEN"),
                ReviewFeedStartup.decide(channel, hasToken = false),
            )
        }
    }

    @Test
    fun `the token alone collects the reviews and says the feed channel is missing`() {
        assertEquals(
            ReviewFeedStartup.Collect("Review feed disabled: REVIEW_FEED_CHANNEL_ID is not set; reviews are still collected"),
            ReviewFeedStartup.decide(null, hasToken = true),
        )
    }

    @Test
    fun `a channel and the token also mirror the reviews into that channel`() {
        assertEquals(ReviewFeedStartup.On(42L), ReviewFeedStartup.decide(42L, hasToken = true))
    }
}
