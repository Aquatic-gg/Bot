package gg.aquatic.bot.discord

import gg.aquatic.bot.command.CommandRegistry
import gg.aquatic.bot.panel.auth.MemberRoles
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.requests.restaction.CacheRestAction
import net.dv8tion.jda.api.exceptions.InvalidTokenException
import net.dv8tion.jda.api.requests.GatewayIntent
import net.dv8tion.jda.api.interactions.commands.build.CommandData
import net.dv8tion.jda.api.requests.restaction.CommandListUpdateAction
import java.util.concurrent.CompletableFuture
import kotlin.time.Duration.Companion.seconds
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DiscordServiceTest {
    private val token = "token-sentinel-1"
    private val guildId = 4242L

    private fun readyClient(guild: Guild?): JDA {
        val client = mockk<JDA>(relaxUnitFun = true)
        every { client.awaitReady() } returns client
        every { client.getGuildById(guildId) } returns guild
        return client
    }

    @Test
    fun `a role lookup that never answers is unavailable after 10 seconds`() = runTest {
        val sync = mockk<CommandListUpdateAction>()
        every { sync.addCommands(any<Collection<CommandData>>()) } returns sync
        every { sync.submit() } returns CompletableFuture.completedFuture(emptyList())
        val lookup = mockk<CacheRestAction<Member>>()
        every { lookup.useCache(false) } returns lookup
        every { lookup.submit() } returns CompletableFuture<Member>()
        val guild = mockk<Guild>()
        every { guild.updateCommands() } returns sync
        every { guild.retrieveMemberById(77L) } returns lookup
        val client = readyClient(guild)
        every { client.status } returns JDA.Status.CONNECTED
        val service = DiscordService(token, guildId, CommandRegistry()) { client }
        service.start()

        val result = async { service.memberRoles(77L) }
        advanceTimeBy(9.seconds)
        assertFalse(result.isCompleted)
        advanceTimeBy(2.seconds)

        assertEquals(MemberRoles.Unavailable, result.await())
    }

    @Test
    fun `a rejected token is reported by variable name and never echoes the token`() = runTest {
        val service = DiscordService(token, guildId, CommandRegistry()) { throw InvalidTokenException() }

        val failure = assertFailsWith<IllegalStateException> { service.start() }

        assertTrue("DISCORD_TOKEN" in failure.message.orEmpty())
        assertFalse(token in failure.message.orEmpty())
        assertFalse(service.probe.check())
    }

    @Test
    fun `a login refused for the missing members intent names the portal toggle and keeps the cause`() = runTest {
        val jdaFailure = IllegalStateException(
            "Was shutdown trying to await status.\nReason: You tried turning on an intent you aren't allowed to use. " +
                "For more information check https://jda.wiki/using-jda/troubleshooting/#im-getting-closecode4014-disallowed-intents",
        )
        val client = mockk<JDA>(relaxUnitFun = true)
        every { client.awaitReady() } throws jdaFailure
        val service = DiscordService(token, guildId, CommandRegistry()) { client }

        val failure = assertFailsWith<IllegalStateException> { service.start() }

        assertTrue("Server Members Intent" in failure.message.orEmpty())
        assertTrue("Message Content Intent" in failure.message.orEmpty())
        assertEquals(jdaFailure.message, failure.cause?.message)
        verify(exactly = 1) { client.shutdownNow() }
    }

    @Test
    fun `message intents are requested only when the tickets read messages`() {
        assertEquals(setOf(GatewayIntent.GUILD_MEMBERS), DiscordService.intents(readMessages = false))
        assertEquals(
            setOf(GatewayIntent.GUILD_MEMBERS, GatewayIntent.GUILD_MESSAGES, GatewayIntent.MESSAGE_CONTENT),
            DiscordService.intents(readMessages = true),
        )
    }

    @Test
    fun `an unrelated startup failure passes through unchanged`() {
        val unrelated = IllegalStateException("Was shutdown trying to await status.\nReason: Invalid shard configuration")

        assertEquals(unrelated, DiscordService.startupFailure(unrelated))
    }

    @Test
    fun `a failed start closes the client it opened`() = runTest {
        val client = readyClient(guild = null)
        val service = DiscordService(token, guildId, CommandRegistry()) { client }

        val failure = assertFailsWith<IllegalStateException> { service.start() }

        assertTrue("DISCORD_GUILD_ID" in failure.message.orEmpty())
        verify(exactly = 1) { client.shutdownNow() }
        assertEquals(-1L, service.gatewayPing())
    }

    @Test
    fun `a successful start syncs the guild commands and reports the gateway as connected`() = runTest {
        val sync = mockk<CommandListUpdateAction>()
        every { sync.addCommands(any<Collection<CommandData>>()) } returns sync
        every { sync.submit() } returns CompletableFuture.completedFuture(emptyList())
        val guild = mockk<Guild>()
        every { guild.updateCommands() } returns sync
        val client = readyClient(guild)
        every { client.status } returns JDA.Status.CONNECTED
        val service = DiscordService(token, guildId, CommandRegistry()) { client }

        service.start()

        verify(exactly = 1) { sync.addCommands(any<Collection<CommandData>>()) }
        assertTrue(service.probe.check())
    }
}
