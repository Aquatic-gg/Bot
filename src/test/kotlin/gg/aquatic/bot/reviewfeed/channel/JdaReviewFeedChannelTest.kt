package gg.aquatic.bot.reviewfeed.channel

import gg.aquatic.bot.reviewfeed.ReviewFeedCard
import io.mockk.every
import io.mockk.mockk
import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.ErrorResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class JdaReviewFeedChannelTest {
    private val card = ReviewFeedCard(
        title = "★★★☆☆ Aquatic Crates",
        description = "Great *plugin* [click](https://evil.example) @​everyone",
        verifiedBuyer = true,
        footer = "Aquatic reviews · BuiltByBit #4242",
        linkUrl = "https://builtbybit.com/resources/77",
    )

    private fun discord(response: ErrorResponse): ErrorResponseException {
        val failure = mockk<ErrorResponseException>()
        every { failure.errorResponse } returns response
        return failure
    }

    @Test
    fun `a message is sent without notifications and without any mention`() {
        val data = JdaReviewFeedChannel.createData(card)

        assertTrue(data.isSuppressedNotifications)
        assertEquals(emptySet(), data.allowedMentions.toSet())
    }

    @Test
    fun `an edit replaces the message and still allows no mention`() {
        val data = JdaReviewFeedChannel.editData(card)

        assertEquals(emptySet(), data.allowedMentions.toSet())
        assertEquals(card.footer, data.embeds.single().footer?.text)
        assertEquals(1, data.components.flatMap { checkNotNull(it.asActionRow()).components }.size)
    }

    @Test
    fun `review markdown is escaped so no link is masked`() {
        val description = checkNotNull(JdaReviewFeedChannel.createData(card).embeds.single().description)

        assertTrue(description.contains("\\*plugin\\*"), description)
        assertTrue(description.contains("\\[click\\]"), description)
        assertFalse(description.contains("[click]("), description)
    }

    @Test
    fun `escaped text stays inside the embed description limit`() {
        val embed = JdaReviewFeedChannel.createData(card.copy(description = "*".repeat(3500))).embeds.single()

        assertTrue(checkNotNull(embed.description).length <= MessageEmbed.DESCRIPTION_MAX_LENGTH)
    }

    @Test
    fun `the badge is a field only for a verified buyer`() {
        val verified = JdaReviewFeedChannel.createData(card).embeds.single()
        val plain = JdaReviewFeedChannel.createData(card.copy(verifiedBuyer = false)).embeds.single()

        assertEquals(listOf("Verified buyer"), verified.fields.map { it.value })
        assertTrue(plain.fields.isEmpty())
    }

    @Test
    fun `a card without a link carries no component row`() {
        assertTrue(JdaReviewFeedChannel.createData(card.copy(linkUrl = null)).components.isEmpty())
    }

    @Test
    fun `an unknown message means the message is gone and nothing else does`() {
        assertTrue(JdaReviewFeedChannel.isMissing(discord(ErrorResponse.UNKNOWN_MESSAGE)))
        assertFalse(JdaReviewFeedChannel.isMissing(discord(ErrorResponse.MISSING_PERMISSIONS)))
        assertFalse(JdaReviewFeedChannel.isMissing(discord(ErrorResponse.UNKNOWN_CHANNEL)))
    }
}
