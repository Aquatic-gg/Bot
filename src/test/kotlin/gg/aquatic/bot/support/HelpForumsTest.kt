package gg.aquatic.bot.support

import gg.aquatic.bot.analysis.source.TextFetcher
import gg.aquatic.bot.config.SupportEnvConfig
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.channel.ChannelType
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel
import net.dv8tion.jda.api.entities.channel.unions.IThreadContainerUnion
import net.dv8tion.jda.api.events.message.MessageReceivedEvent
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HelpForumsTest {
    @Test
    fun `only active failures need a startup log`() {
        for (text in listOf(
            "How can I make an exception?", "Plugin no longer crashes", "Plugin crashed but works now",
            "Resolved: plugin failed to load", "Server crashes https://example.org/log", "Crash course",
        )) {
            assertEquals(false, HelpForums.needsLog(text), text)
        }
        assertTrue(HelpForums.needsLog("My server keeps crashing"))
        assertTrue(HelpForums.needsLog("The plugin throws an exception"))
    }

    @Test
    fun `forum configuration defaults off and rejects malformed or duplicated ids`() {
        val errors = mutableListOf<String>()
        assertTrue(SupportEnvConfig.load(emptyMap(), errors).isEmpty())
        fun parse(value: String) = SupportEnvConfig.load(mapOf("HELP_FORUM_IDS" to value), errors)
        assertEquals(setOf(1L, 2L), parse("1, 2"))
        assertTrue(errors.isEmpty())
        for (invalid in listOf("1,1", "0", "1,", "-1", "bad", (1..21).joinToString(","))) {
            assertTrue(parse(invalid).isEmpty())
        }
        assertEquals(6, errors.size)
    }

    @Test
    fun `only the configured guild forum starter can trigger the missing log prompt`() = runBlocking {
        val parent = mockk<IThreadContainerUnion>()
        every { parent.idLong } returns 2L
        every { parent.type } returns ChannelType.FORUM
        val thread = mockk<ThreadChannel>()
        every { thread.idLong } returns 3L
        every { thread.parentChannel } returns parent
        every { thread.isLocked } returns false
        every { thread.isArchived } returns false
        val guild = mockk<Guild>()
        every { guild.idLong } returns 1L
        every { guild.getThreadChannelById(3L) } returns thread
        val message = mockk<Message>()
        every { message.idLong } returns 3L
        every { message.attachments } returns emptyList()
        every { message.contentRaw } returns "Plugin failed to enable with PRIVATE_SECRET"
        val event = mockk<MessageReceivedEvent>()
        every { event.guild } returns guild
        every { event.isFromGuild } returns true
        every { event.isWebhookMessage } returns false
        every { event.author } returns mockk { every { isBot } returns false }
        every { event.channelType } returns ChannelType.GUILD_PUBLIC_THREAD
        every { event.channel } returns mockk { every { asThreadChannel() } returns thread }
        every { event.message } returns message
        val posted = Channel<String>(Channel.UNLIMITED)
        val forums = HelpForums(1, setOf(2L), mockk<TextFetcher>(), { _, text -> posted.send(text) }) { guild }
        try {
            every { guild.idLong } returns 4L
            forums.onMessage(event)
            every { guild.idLong } returns 1L
            every { parent.idLong } returns 4L
            forums.onMessage(event)
            every { parent.idLong } returns 2L
            every { parent.type } returns ChannelType.TEXT
            forums.onMessage(event)
            every { parent.type } returns ChannelType.FORUM
            repeat(3) { forums.onMessage(event) }
            val hint = withTimeout(5000) { posted.receive() }
            assertContains(hint, "sanitized startup log")
            assertTrue("PRIVATE_SECRET" !in hint)
            assertTrue(posted.tryReceive().isFailure)
        } finally {
            forums.stop()
        }
    }
}
