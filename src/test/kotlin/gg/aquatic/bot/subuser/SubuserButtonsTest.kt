package gg.aquatic.bot.subuser

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.User
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent
import net.dv8tion.jda.api.interactions.InteractionHook
import net.dv8tion.jda.api.requests.restaction.WebhookMessageCreateAction
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals

class SubuserButtonsTest {
    private val service = mockk<SubuserService>()
    private val buttons = SubuserButtons(service)
    private val sent = slot<String>()
    private val event = mockk<ButtonInteractionEvent>()

    init {
        val reply = mockk<ReplyCallbackAction>()
        val hook = mockk<InteractionHook>()
        val action = mockk<WebhookMessageCreateAction<Message>>()
        every { event.deferReply(true) } returns reply
        every { reply.submit() } returns CompletableFuture.completedFuture(hook)
        every { event.hook } returns hook
        every { action.submit() } returns CompletableFuture.completedFuture<Message>(null)
        every { hook.sendMessage(capture(sent)) } returns action
        every { event.user } returns mockk<User> { every { idLong } returns CLICKER }
    }

    @Test
    fun `the clicking member is the one the service checks, not anything in the id`() = runTest {
        coEvery { service.accept(42L, CLICKER) } returns InvitationAnswer.Accepted("Crates")
        coEvery { service.decline(43L, CLICKER) } returns InvitationAnswer.Declined("Crates")

        buttons.handle(event, "accept:42")
        assertEquals("You now share access to Crates.", sent.captured)
        buttons.handle(event, "decline:43")
        assertEquals("You declined the invitation to Crates.", sent.captured)
    }

    @Test
    fun `a malformed id is answered and never reaches the service`() = runTest {
        listOf("", "accept", "accept:-1", "accept:abc", "approve:1", "accept:1:2").forEach {
            buttons.handle(event, it)
            assertEquals("This invitation is not available.", sent.captured)
        }
        coVerify(exactly = 0) { service.accept(any(), any()) }
        coVerify(exactly = 0) { service.decline(any(), any()) }
    }

    private companion object {
        const val CLICKER = 77L
    }
}
