package gg.aquatic.bot.command

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ModalRegistryTest {
    private val registry = ModalRegistry()
    private val reply = mockk<ReplyCallbackAction>(relaxed = true)
    private val said = slot<String>()

    private class Recorder(override val prefix: String, val failure: Exception? = null) : ModalHandler {
        val calls = mutableListOf<String>()

        override suspend fun handle(event: ModalInteractionEvent, payload: String) {
            calls += payload
            failure?.let { throw it }
        }
    }

    private fun submit(id: String): ModalInteractionEvent {
        val event = mockk<ModalInteractionEvent>()
        every { event.modalId } returns id
        every { event.isAcknowledged } returns false
        every { event.reply(capture(said)) } returns reply
        every { reply.setEphemeral(true) } returns reply
        return event
    }

    @Test
    fun `a modal reaches only the handler of its prefix, with the rest of the id`() = runTest {
        val ticket = Recorder("ticket")
        val verify = Recorder("verify")
        registry.register(ticket)
        registry.register(verify)

        registry.dispatch(submit("verify:claim:BUILTBYBIT"))
        registry.dispatch(submit("ticket:open"))

        assertEquals(listOf("claim:BUILTBYBIT"), verify.calls)
        assertEquals(listOf("open"), ticket.calls)
    }

    @Test
    fun `an unknown prefix and an id without a prefix are answered privately and reach nobody`() = runTest {
        val handler = Recorder("ticket")
        registry.register(handler)

        listOf("nope:1", "ticketx:1", "ticket", "").forEach {
            registry.dispatch(submit(it))
            assertEquals("That form is no longer available.", said.captured)
        }

        assertEquals(emptyList(), handler.calls)
        verify(exactly = 4) { reply.setEphemeral(true) }
    }

    @Test
    fun `a failing handler answers privately`() = runTest {
        registry.register(Recorder("ticket", IllegalStateException("boom")))

        registry.dispatch(submit("ticket:open"))

        assertEquals("Something went wrong handling that form.", said.captured)
    }

    @Test
    fun `a prefix is registered once and must be well formed`() {
        registry.register(Recorder("ticket"))

        assertFailsWith<IllegalArgumentException> { registry.register(Recorder("ticket")) }
        listOf("", "Ticket", "1abc", "a:b", "a".repeat(33)).forEach {
            assertFailsWith<IllegalArgumentException>("'$it'") { registry.register(Recorder(it)) }
        }
    }
}
