package gg.aquatic.bot.showcase

import io.mockk.every
import io.mockk.mockk
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.ErrorResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class JdaShowcaseChannelTest {
    private val card = ShowcaseCard(
        title = "Aquatic Crates",
        fields = listOf(ShowcaseField("Version", "1.2.3"), ShowcaseField("Rating", "4.5/5 (10 reviews)", inline = false)),
        buttons = listOf(ShowcaseButton("SpigotMC - 9.99 EUR", "https://spigotmc.org/x"), ShowcaseButton("Polymart - Free", "https://polymart.org/y")),
    )

    private fun discord(response: ErrorResponse): ErrorResponseException {
        val failure = mockk<ErrorResponseException>()
        every { failure.errorResponse } returns response
        return failure
    }

    @Test
    fun `a message is sent without notifications and without any mention`() {
        val data = JdaShowcaseChannel.createData(card)

        assertTrue(data.isSuppressedNotifications)
        assertEquals(emptySet(), data.allowedMentions.toSet())
    }

    @Test
    fun `the card becomes one embed with its fields and the marker footer`() {
        val embed = JdaShowcaseChannel.createData(card).embeds.single()

        assertEquals("Aquatic Crates", embed.title)
        assertEquals(ShowcaseCard.MARKER, embed.footer?.text)
        assertEquals(listOf("Version", "Rating"), embed.fields.map { it.name })
        assertEquals(listOf(true, false), embed.fields.map { it.isInline })
    }

    @Test
    fun `every buy link is a link button in one row`() {
        val buttons = JdaShowcaseChannel.createData(card).components.flatMap { row ->
            checkNotNull(row.asActionRow()).components.map { it.asButton() }
        }

        assertEquals(listOf("SpigotMC - 9.99 EUR", "Polymart - Free"), buttons.map { it.label })
        assertEquals(listOf("https://spigotmc.org/x", "https://polymart.org/y"), buttons.map { it.url })
    }

    @Test
    fun `a card without buttons carries no component row`() {
        assertTrue(JdaShowcaseChannel.createData(card.copy(buttons = emptyList())).components.isEmpty())
    }

    @Test
    fun `an edit replaces the message and still allows no mention`() {
        val data = JdaShowcaseChannel.editData(card)

        assertEquals(emptySet(), data.allowedMentions.toSet())
        assertEquals("Aquatic Crates", data.embeds.single().title)
        assertEquals(2, data.components.flatMap { checkNotNull(it.asActionRow()).components }.size)
    }

    @Test
    fun `an unknown message means the message is gone and nothing else does`() {
        assertTrue(JdaShowcaseChannel.isMissing(discord(ErrorResponse.UNKNOWN_MESSAGE)))
        assertFalse(JdaShowcaseChannel.isMissing(discord(ErrorResponse.MISSING_PERMISSIONS)))
        assertFalse(JdaShowcaseChannel.isMissing(discord(ErrorResponse.UNKNOWN_CHANNEL)))
    }
}
