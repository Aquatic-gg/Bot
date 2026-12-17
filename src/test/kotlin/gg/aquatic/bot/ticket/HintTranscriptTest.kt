package gg.aquatic.bot.ticket

import io.mockk.every
import io.mockk.mockk
import net.dv8tion.jda.api.components.MessageTopLevelComponentUnion
import net.dv8tion.jda.api.components.textdisplay.TextDisplay
import net.dv8tion.jda.api.entities.Message
import kotlin.test.Test
import kotlin.test.assertEquals

class HintTranscriptTest {
    @Test
    fun `only own hints with empty raw content are restored and bounded`() {
        val message = mockk<Message>()
        every { message.contentRaw } returns ""
        every { message.author.idLong } returns 1L
        every { message.jda.selfUser.idLong } returns 1L
        val hint = "YAML #1: missing key\n- Update the plugin."
        fun display(text: String) {
            val component = TextDisplay.of(text) as MessageTopLevelComponentUnion
            every { message.components } returns listOf(component)
        }
        display(hint)
        assertEquals(hint, JdaTicketDiscord.transcriptText(message))
        display("x".repeat(2001))
        assertEquals(2000, JdaTicketDiscord.transcriptText(message).length)
        every { message.author.idLong } returns 2L
        assertEquals("", JdaTicketDiscord.transcriptText(message))
        every { message.contentRaw } returns "plain"
        assertEquals("plain", JdaTicketDiscord.transcriptText(message))
    }
}
