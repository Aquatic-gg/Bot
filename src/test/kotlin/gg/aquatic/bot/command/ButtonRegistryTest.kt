package gg.aquatic.bot.command

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ButtonRegistryTest {
    private val registry = ButtonRegistry()
    private val reply = mockk<ReplyCallbackAction>(relaxed = true)
    private val said = slot<String>()

    private class Recorder(override val prefix: String, val failure: Exception? = null) : ButtonHandler {
        val calls = mutableListOf<String>()

        override suspend fun handle(event: ButtonInteractionEvent, payload: String) {
            calls += payload
            failure?.let { throw it }
        }
    }

    private fun click(id: String): ButtonInteractionEvent {
        val event = mockk<ButtonInteractionEvent>()
        every { event.componentId } returns id
        every { event.isAcknowledged } returns false
        every { event.reply(capture(said)) } returns reply
        every { reply.setEphemeral(true) } returns reply
        return event
    }

    @Test
    fun `a click goes to the handler of its prefix with the rest of the id`() = runTest {
        val subuser = Recorder("subuser")
        val other = Recorder("other")
        registry.register(subuser)
        registry.register(other)

        registry.dispatch(click("subuser:accept:5"))
        registry.dispatch(click("other:x:y:z"))

        assertEquals(listOf("accept:5"), subuser.calls)
        assertEquals(listOf("x:y:z"), other.calls)
    }

    @Test
    fun `an unknown prefix and an id without a prefix are answered privately and reach nobody`() = runTest {
        val handler = Recorder("subuser")
        registry.register(handler)

        listOf("nope:1", "subuserx:1", "subuser", "").forEach {
            registry.dispatch(click(it))
            assertEquals("That button is no longer available.", said.captured)
        }

        assertEquals(emptyList(), handler.calls)
        verify(exactly = 4) { reply.setEphemeral(true) }
    }

    @Test
    fun `a failing handler answers privately`() = runTest {
        registry.register(Recorder("subuser", IllegalStateException("boom")))

        registry.dispatch(click("subuser:x"))

        assertEquals("Something went wrong handling that button.", said.captured)
    }

    @Test
    fun `a prefix is registered once and must be well formed`() {
        registry.register(Recorder("subuser"))

        assertFailsWith<IllegalArgumentException> { registry.register(Recorder("subuser")) }
        listOf("", "Subuser", "1abc", "a:b", "a".repeat(33)).forEach {
            assertFailsWith<IllegalArgumentException>("'$it'") { registry.register(Recorder(it)) }
        }
    }
}
