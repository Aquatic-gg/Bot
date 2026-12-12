package gg.aquatic.bot.command

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.commands.build.Commands
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CommandRegistryTest {
    private class FakeCommand(name: String, private val onExecute: suspend () -> Unit = {}) : SlashCommand {
        override val data: SlashCommandData = Commands.slash(name, "test command")

        override suspend fun execute(event: SlashCommandInteractionEvent) = onExecute()
    }

    private fun replyingEvent(commandName: String): Pair<SlashCommandInteractionEvent, ReplyCallbackAction> {
        val action = mockk<ReplyCallbackAction>(relaxed = true)
        every { action.setEphemeral(true) } returns action
        val event = mockk<SlashCommandInteractionEvent>()
        every { event.name } returns commandName
        every { event.isAcknowledged } returns false
        every { event.reply(any<String>()) } returns action
        return event to action
    }

    @Test
    fun `register rejects a second command with the same name`() {
        val registry = CommandRegistry()
        registry.register(FakeCommand("health"))

        val failure = assertFailsWith<IllegalArgumentException> { registry.register(FakeCommand("health")) }

        assertTrue("health" in failure.message.orEmpty())
        assertEquals(1, registry.definitions().size)
    }

    @Test
    fun `failing command gets an ephemeral error reply`() = runTest {
        val registry = CommandRegistry()
        registry.register(FakeCommand("health", onExecute = { error("boom") }))
        val (event, action) = replyingEvent("health")

        registry.dispatch(event)

        verify(exactly = 1) { action.setEphemeral(true) }
        verify(exactly = 1) { action.queue() }
    }

    @Test
    fun `unknown command gets an ephemeral reply instead of silence`() = runTest {
        val registry = CommandRegistry()
        val (event, action) = replyingEvent("gone")

        registry.dispatch(event)

        verify(exactly = 1) { action.setEphemeral(true) }
        verify(exactly = 1) { action.queue() }
    }
}
