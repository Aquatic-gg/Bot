package gg.aquatic.bot.discord

import gg.aquatic.bot.command.CommandRegistry
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.exceptions.InvalidTokenException
import net.dv8tion.jda.api.interactions.commands.build.CommandData
import net.dv8tion.jda.api.requests.restaction.CommandListUpdateAction
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DiscordServiceTest {
    private val token = "token-sentinel-1"
    private val guildId = 4242L

    private fun readyClient(guild: Guild?): JDA {
        val client = mockk<JDA>(relaxed = true)
        every { client.awaitReady() } returns client
        every { client.getGuildById(guildId) } returns guild
        return client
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
        every { client.gatewayPing } returns 42L
        val service = DiscordService(token, guildId, CommandRegistry()) { client }

        service.start()

        verify(exactly = 1) { sync.addCommands(any<Collection<CommandData>>()) }
        assertTrue(service.probe.check())
        assertEquals(42L, service.gatewayPing())
    }
}
