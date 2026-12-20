package gg.aquatic.bot.reviewfeed

import kotlin.test.Test
import kotlin.test.assertEquals

class ReviewFeedStartupTest {
    @Test
    fun `without the token nothing runs and the token is named, channel or not`() {
        for (channel in listOf(null, 42L)) {
            assertEquals(
                ReviewFeedStartup.Off("Review feed disabled: it needs BUILTBYBIT_API_TOKEN"),
                ReviewFeedStartup.decide(channel, hasToken = false),
            )
        }
    }

    @Test
    fun `a token without a channel turns the feed off and says the channel is missing`() {
        assertEquals(
            ReviewFeedStartup.Off(ReviewFeedStartup.NO_CHANNEL),
            ReviewFeedStartup.decide(null, hasToken = true),
        )
    }

    @Test
    fun `a channel and the token also mirror the reviews into that channel`() {
        assertEquals(ReviewFeedStartup.On(42L), ReviewFeedStartup.decide(42L, hasToken = true))
    }
}
