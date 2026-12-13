package gg.aquatic.bot.ticket

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.User
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent
import net.dv8tion.jda.api.interactions.InteractionHook
import net.dv8tion.jda.api.requests.restaction.WebhookMessageEditAction
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals

class TicketInteractionsTest {
    private val service = mockk<TicketService>()
    private val interactions = TicketInteractions(service, GUILD, CHANNEL, ROLE)
    private val order = mutableListOf<String>()

    private fun click(customId: String): ButtonInteractionEvent {
        val guild = mockk<Guild>()
        every { guild.idLong } returns GUILD
        val user = mockk<User>()
        every { user.idLong } returns 9L
        val event = mockk<ButtonInteractionEvent>()
        every { event.componentId } returns customId
        every { event.guild } returns guild
        every { event.user } returns user
        every { event.member } returns null
        return event
    }

    private fun replyAction(): ReplyCallbackAction {
        val action = mockk<ReplyCallbackAction>()
        every { action.setEphemeral(true) } returns action
        every { action.submit() } returns CompletableFuture.completedFuture(mockk<InteractionHook>())
        return action
    }

    @Test
    fun `a close click is acknowledged before the service is asked and the answer edits the acknowledgement`() = runTest {
        val event = click("ticket:close:5")
        val ack = replyAction()
        every { event.deferReply(true) } answers {
            order += "ack"
            ack
        }
        val edit = mockk<WebhookMessageEditAction<Message>>()
        every { edit.setAllowedMentions(any()) } returns edit
        every { edit.submit() } returns CompletableFuture.completedFuture(mockk<Message>())
        val hook = mockk<InteractionHook>()
        every { hook.editOriginal(any<String>()) } answers {
            order += "answer:${firstArg<String>()}"
            edit
        }
        every { event.hook } returns hook
        coEvery { service.close(9L, false, 5L) } coAnswers {
            order += "service"
            "closed"
        }

        interactions.onButton(event)

        assertEquals(listOf("ack", "service", "answer:closed"), order)
    }

    @Test
    fun `a failing service answers privately instead of leaving the click unanswered`() = runTest {
        val event = click("ticket:claim:5")
        every { event.deferReply(true) } returns replyAction()
        val edit = mockk<WebhookMessageEditAction<Message>>()
        every { edit.setAllowedMentions(any()) } returns edit
        every { edit.submit() } returns CompletableFuture.completedFuture(mockk<Message>())
        val hook = mockk<InteractionHook>()
        every { hook.editOriginal(any<String>()) } returns edit
        every { event.hook } returns hook
        coEvery { service.claim(any(), any(), any()) } throws IllegalStateException("database is down")

        interactions.onButton(event)

        verify(exactly = 1) { hook.editOriginal("Something went wrong. Please try again.") }
    }

    @Test
    fun `a malformed ticket id answers privately and asks nothing of the service`() = runTest {
        val event = click("ticket:close:abc")
        every { event.reply("That button is no longer valid.") } returns replyAction()

        interactions.onButton(event)

        verify(exactly = 1) { event.reply("That button is no longer valid.") }
        coVerify(exactly = 0) { service.close(any(), any(), any()) }
    }

    @Test
    fun `a click from another guild is refused before the service is asked`() = runTest {
        val event = click("ticket:close:5")
        val other = mockk<Guild>()
        every { other.idLong } returns GUILD + 1
        every { event.guild } returns other
        every { event.reply("That button is no longer valid.") } returns replyAction()

        interactions.onButton(event)

        coVerify(exactly = 0) { service.close(any(), any(), any()) }
    }

    @Test
    fun `a component of another feature is left alone`() = runTest {
        val event = mockk<ButtonInteractionEvent>()
        every { event.componentId } returns "panel:refresh"

        interactions.onButton(event)

        coVerify(exactly = 0) { service.close(any(), any(), any()) }
    }

    private companion object {
        const val GUILD = 1L
        const val CHANNEL = 2L
        const val ROLE = 3L
    }
}
