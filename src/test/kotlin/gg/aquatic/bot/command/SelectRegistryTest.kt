package gg.aquatic.bot.command

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.events.interaction.component.StringSelectInteractionEvent
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SelectRegistryTest {
    private val registry = SelectRegistry()
    private val reply = mockk<ReplyCallbackAction>(relaxed = true)
    private val said = slot<String>()

    private class Recorder(override val prefix: String, val failure: Exception? = null) : SelectHandler {
        val calls = mutableListOf<String>()

        override suspend fun handle(event: StringSelectInteractionEvent, payload: String) {
            calls += payload
            failure?.let { throw it }
        }
    }

    private fun submit(id: String): StringSelectInteractionEvent {
        val event = mockk<StringSelectInteractionEvent>()
        every { event.componentId } returns id
        every { event.isAcknowledged } returns false
        every { event.reply(capture(said)) } returns reply
        every { reply.setEphemeral(true) } returns reply
        return event
    }

    @Test
    fun `a submission goes to the handler of its prefix with the rest of the id`() = runTest {
        val pings = Recorder("pings")
        registry.register(pings)

        registry.dispatch(submit("pings:pick"))

        assertEquals(listOf("pick"), pings.calls)
    }

    @Test
    fun `an unknown prefix and an id without a prefix are answered privately and reach nobody`() = runTest {
        val handler = Recorder("pings")
        registry.register(handler)

        listOf("nope:1", "pingsx:1", "pings", "").forEach {
            registry.dispatch(submit(it))
            assertEquals("That menu is no longer available.", said.captured)
        }

        assertEquals(emptyList(), handler.calls)
    }

    @Test
    fun `a failing handler answers privately`() = runTest {
        registry.register(Recorder("pings", IllegalStateException("boom")))

        registry.dispatch(submit("pings:pick"))

        assertEquals("Something went wrong handling that menu.", said.captured)
    }

    @Test
    fun `a prefix is registered once and must be well formed`() {
        registry.register(Recorder("pings"))

        assertFailsWith<IllegalArgumentException> { registry.register(Recorder("pings")) }
        listOf("", "Pings", "1abc", "a:b").forEach { assertFailsWith<IllegalArgumentException>("'$it'") { registry.register(Recorder(it)) } }
    }
}
