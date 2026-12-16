package gg.aquatic.bot.ticket

import gg.aquatic.bot.command.ButtonRegistry
import gg.aquatic.bot.privacy.MemberOperations
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.User
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent
import net.dv8tion.jda.api.interactions.InteractionHook
import net.dv8tion.jda.api.requests.restaction.WebhookMessageEditAction
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction
import org.junit.jupiter.api.Timeout
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class TicketInteractionsTest {
    private val service = mockk<TicketService>()
    private val operations = MemberOperations()
    private val interactions = TicketInteractions(service, GUILD, CHANNEL, ROLE, operations)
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

    private fun submission(ack: ReplyCallbackAction): ModalInteractionEvent {
        val event = mockk<ModalInteractionEvent>()
        every { event.modalId } returns TicketCustomId.open()
        every { event.guild } returns mockk<Guild> { every { idLong } returns GUILD }
        every { event.user } returns mockk<User> { every { idLong } returns 9L }
        every { event.getValue(any<String>()) } returns null
        every { event.deferReply(true) } returns ack
        return event
    }

    @Test
    fun `a refused submission edits only the private acknowledgement`() = runTest {
        val event = submission(replyAction())
        val edit = mockk<WebhookMessageEditAction<Message>>()
        every { edit.setAllowedMentions(any()) } returns edit
        every { edit.submit() } returns CompletableFuture.completedFuture(mockk<Message>())
        val hook = mockk<InteractionHook>()
        every { hook.editOriginal(any<String>()) } returns edit
        every { event.hook } returns hook
        coEvery { service.open(9L, any()) } returns "Ticket refused."

        interactions.onModal(event)

        verify(exactly = 1) { event.deferReply(true) }
        verify(exactly = 1) { hook.editOriginal("Ticket refused.") }
        verify(exactly = 1) { edit.submit() }
    }

    @Test
    fun `a pending ticket acknowledgement blocks erasure until cancellation`() = runTest {
        val ack = replyAction()
        val pending = CompletableFuture<InteractionHook>()
        every { ack.submit() } returns pending
        val event = submission(ack)
        val submission = async(start = CoroutineStart.UNDISPATCHED) { interactions.onModal(event) }
        verify { ack.submit() }
        assertNull(operations.beginErasure(9L))
        submission.cancelAndJoin()
        assertNotNull(operations.beginErasure(9L)).close()
        coVerify(exactly = 0) { service.open(any(), any()) }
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
    @Timeout(value = 10, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    fun `a product lookup that never answers is cut at two seconds and the click gets a private answer`() = runTest {
        val release = CountDownLatch(1)
        val event = click(TicketCustomId.open())
        every { event.reply("Tickets are slow to answer right now. Please try again.") } returns replyAction()
        coEvery { service.products() } coAnswers {
            release.await(30, TimeUnit.SECONDS)
            emptyList()
        }
        try {
            TicketInteractions(service, GUILD, CHANNEL, ROLE, operations, Dispatchers.IO).onButton(event)

            verify(exactly = 1) { event.reply("Tickets are slow to answer right now. Please try again.") }
            assertEquals(2_000L, testScheduler.currentTime)
        } finally {
            release.countDown()
        }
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
    fun `a ticket claim click reaches the ticket handler exactly once through the registry, another feature's click never does`() = runTest {
        val registry = ButtonRegistry().apply { register(TicketButtons(interactions)) }
        val event = click("ticket:claim:5")
        every { event.deferReply(true) } returns replyAction()
        val edit = mockk<WebhookMessageEditAction<Message>>()
        every { edit.setAllowedMentions(any()) } returns edit
        every { edit.submit() } returns CompletableFuture.completedFuture(mockk<Message>())
        val hook = mockk<InteractionHook>()
        every { hook.editOriginal(any<String>()) } returns edit
        every { event.hook } returns hook
        coEvery { service.claim(9L, false, 5L) } returns "claimed"

        registry.dispatch(event)

        coVerify(exactly = 1) { service.claim(9L, false, 5L) }
        verify(exactly = 1) { hook.editOriginal("claimed") }

        val other = mockk<ButtonInteractionEvent>()
        every { other.componentId } returns "panel:refresh"
        every { other.isAcknowledged } returns false
        val reply = replyAction()
        every { reply.queue() } just Runs
        every { other.reply("That button is no longer available.") } returns reply

        registry.dispatch(other)

        coVerify(exactly = 1) { service.claim(any(), any(), any()) }
        coVerify(exactly = 0) { service.close(any(), any(), any()) }
    }

    private companion object {
        const val GUILD = 1L
        const val CHANNEL = 2L
        const val ROLE = 3L
    }
}
