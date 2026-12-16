package gg.aquatic.bot.ticket

import gg.aquatic.bot.analysis.AnalysisReply
import gg.aquatic.bot.analysis.AnalysisRunner
import gg.aquatic.bot.analysis.log.LogAnalyzer
import gg.aquatic.bot.analysis.log.LogRuleCatalog
import gg.aquatic.bot.analysis.source.TextFetcher
import gg.aquatic.bot.privacy.MemberOperations
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.User
import net.dv8tion.jda.api.entities.channel.ChannelType
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel
import net.dv8tion.jda.api.entities.channel.unions.IThreadContainerUnion
import net.dv8tion.jda.api.events.message.MessageReceivedEvent
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class TicketLogAnalysisTest {
    private val discord = FakeTicketDiscord()
    private val service = mockk<TicketService>()
    private val requested = mutableListOf<String>()
    private val answered = CompletableDeferred<Unit>()
    private val log = assertNotNull(TicketLogAnalysisTest::class.java.getResourceAsStream("/logs/paper-java-too-old.log")?.use { it.readBytes() })

    private val client = HttpClient(MockEngine { request ->
        requested += request.url.toString()
        respond(log)
    })
    private val runner = AnalysisRunner(
        fetch = TextFetcher(client)::fetch,
        analyzers = listOf(LogAnalyzer(LogRuleCatalog.fromClasspath())),
        validate = { threadId, input -> "$threadId/${input.name} needs a number" },
        post = { threadId, text ->
            discord.post(threadId, text)
            answered.complete(Unit)
        },
    )
    private val interactions = TicketInteractions(service, GUILD, CHANNEL, ROLE, MemberOperations(), analysis = runner)

    @AfterTest
    fun stop() {
        runner.stop()
        client.close()
    }

    private fun attachment(name: String): Message.Attachment {
        val attachment = mockk<Message.Attachment>()
        every { attachment.fileName } returns name
        every { attachment.size } returns log.size
        every { attachment.url } returns "https://cdn.discordapp.com/attachments/1/2/$name"
        return attachment
    }

    private fun message(content: String, vararg attachments: Message.Attachment): MessageReceivedEvent {
        val guild = mockk<Guild>()
        every { guild.idLong } returns GUILD
        val author = mockk<User>()
        every { author.isBot } returns false
        val parent = mockk<IThreadContainerUnion>()
        every { parent.idLong } returns CHANNEL
        val thread = mockk<ThreadChannel>()
        every { thread.idLong } returns THREAD
        every { thread.parentChannel } returns parent
        val sent = mockk<Message>()
        every { sent.idLong } returns 999L
        every { sent.contentRaw } returns content
        every { sent.attachments } returns attachments.toList()
        val event = mockk<MessageReceivedEvent>()
        every { event.isFromGuild } returns true
        every { event.author } returns author
        every { event.isWebhookMessage } returns false
        every { event.guild } returns guild
        every { event.channelType } returns ChannelType.GUILD_PRIVATE_THREAD
        every { event.channel } returns mockk { every { asThreadChannel() } returns thread }
        every { event.member } returns null
        every { event.message } returns sent
        return event
    }

    @Test
    fun `a log attached in a ticket thread is answered once in that thread with the fix`() = runBlocking {
        coEvery { service.onMessage(THREAD, false) } returns true

        interactions.onMessage(message("it will not start", attachment("latest.log")))
        withTimeout(10.seconds) { answered.await() }

        val post = discord.posts.single()
        assertEquals(THREAD, post.threadId)
        assertEquals(null, post.pingUserId)
        assertContains(post.text, "A plugin was built for a newer Java than the one your server is running, so the server cannot load it.")
        assertContains(post.text, "Minecraft: `1.21.4`")
        assertTrue(post.text.length <= AnalysisReply.MAX_LENGTH)
        assertEquals(listOf("https://cdn.discordapp.com/attachments/1/2/latest.log"), requested)
    }

    @Test
    fun `a repeated Discord event checks a YAML attachment once without reporting log details`() = runBlocking {
        coEvery { service.onMessage(THREAD, false) } returns true
        val event = message("", attachment("Config.YAML"))
        interactions.onMessage(event)
        withTimeout(10.seconds) { answered.await() }
        interactions.onMessage(event)

        coVerify(exactly = 1) { service.onMessage(THREAD, false) }
        assertEquals("YAML #1: 4/Config.YAML needs a number", discord.posts.single().text)
        assertEquals(listOf("https://cdn.discordapp.com/attachments/1/2/Config.YAML"), requested)
    }

    @Test
    fun `a message in a thread that is not an open ticket is not analyzed`() = runBlocking {
        coEvery { service.onMessage(THREAD, false) } returns false

        interactions.onMessage(message("it will not start", attachment("latest.log")))

        assertTrue(requested.isEmpty())
        assertFalse(answered.isCompleted)
        assertTrue(discord.posts.isEmpty())
    }

    private companion object {
        const val GUILD = 1L
        const val CHANNEL = 2L
        const val ROLE = 3L
        const val THREAD = 4L
    }
}
