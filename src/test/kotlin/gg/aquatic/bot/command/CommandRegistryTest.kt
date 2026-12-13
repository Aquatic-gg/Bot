package gg.aquatic.bot.command

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.events.interaction.command.CommandAutoCompleteInteractionEvent
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.commands.Command
import net.dv8tion.jda.api.requests.restaction.interactions.AutoCompleteCallbackAction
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

    private class CompletingCommand(private val onComplete: suspend () -> List<Command.Choice>) : SlashCommand {
        override val data: SlashCommandData = Commands.slash("faq", "test command")

        override suspend fun execute(event: SlashCommandInteractionEvent) = Unit

        override suspend fun complete(event: CommandAutoCompleteInteractionEvent): List<Command.Choice> = onComplete()
    }

    private fun completionEvent(): Pair<CommandAutoCompleteInteractionEvent, AutoCompleteCallbackAction> {
        val action = mockk<AutoCompleteCallbackAction>(relaxed = true)
        val event = mockk<CommandAutoCompleteInteractionEvent>()
        every { event.name } returns "faq"
        every { event.replyChoices(any<Collection<Command.Choice>>()) } returns action
        return event to action
    }

    @Test
    fun `a failing autocomplete answers with no choices`() = runTest {
        val registry = CommandRegistry()
        registry.register(CompletingCommand { error("boom") })
        val (event, action) = completionEvent()

        registry.complete(event)

        verify(exactly = 1) { event.replyChoices(emptyList<Command.Choice>()) }
        verify(exactly = 1) { action.queue() }
    }

    @Test
    fun `thirty choices are cut to the twenty five Discord accepts`() = runTest {
        val registry = CommandRegistry()
        registry.register(CompletingCommand { (1..30).map { Command.Choice("c$it", "v$it") } })
        val (event, _) = completionEvent()
        val sent = slot<Collection<Command.Choice>>()
        every { event.replyChoices(capture(sent)) } returns mockk(relaxed = true)

        registry.complete(event)

        assertEquals(25, sent.captured.size)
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
