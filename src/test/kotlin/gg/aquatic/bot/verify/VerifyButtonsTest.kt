package gg.aquatic.bot.verify

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent
import net.dv8tion.jda.api.interactions.InteractionHook
import net.dv8tion.jda.api.modals.Modal
import net.dv8tion.jda.api.requests.restaction.interactions.ModalCallbackAction
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals

class VerifyButtonsTest {
    private val buttons = VerifyButtons()
    private val sent = slot<String>()
    private val opened = slot<Modal>()
    private val hook = mockk<InteractionHook>()

    private fun click(id: String, staff: Boolean, inGuild: Boolean = true): ButtonInteractionEvent {
        val event = mockk<ButtonInteractionEvent>()
        val reply = mockk<ReplyCallbackAction>()
        val modal = mockk<ModalCallbackAction>()
        every { event.componentId } returns id
        every { event.guild } returns if (inGuild) mockk<Guild>() else null
        every { event.member } returns mockk<Member> { every { hasPermission(Permission.MANAGE_SERVER) } returns staff }
        every { event.reply(capture(sent)) } returns reply
        every { reply.setEphemeral(true) } returns reply
        every { reply.submit() } returns CompletableFuture.completedFuture(hook)
        every { event.replyModal(capture(opened)) } returns modal
        every { modal.submit() } returns CompletableFuture.completedFuture(null)
        return event
    }

    @Test
    fun `a click without the staff permission is refused privately and opens no form`() = runTest {
        val event = click("verify:approve:5", staff = false)

        buttons.handle(event, "")

        assertEquals(VerifyText.NOT_STAFF, sent.captured)
        verify(exactly = 0) { event.replyModal(any<Modal>()) }
    }

    @Test
    fun `staff get the form of the button they pressed, bound to that review`() = runTest {
        buttons.handle(click("verify:approve:5", staff = true), "")
        assertEquals(VerifyCustomId.approve(5L), opened.captured.id)

        buttons.handle(click("verify:deny:6", staff = true), "")
        assertEquals(VerifyCustomId.deny(6L), opened.captured.id)
    }

    @Test
    fun `a malformed id, a claim id or a click outside the server is answered as unavailable even for staff`() = runTest {
        listOf("verify:approve:abc", "verify:claim:BUILTBYBIT", "verify:approve").forEach {
            val event = click(it, staff = true)
            buttons.handle(event, "")
            assertEquals(VerifyText.NOT_AVAILABLE, sent.captured, it)
            verify(exactly = 0) { event.replyModal(any<Modal>()) }
        }

        buttons.handle(click("verify:approve:5", staff = true, inGuild = false), "")
        assertEquals(VerifyText.NOT_AVAILABLE, sent.captured)
    }
}
