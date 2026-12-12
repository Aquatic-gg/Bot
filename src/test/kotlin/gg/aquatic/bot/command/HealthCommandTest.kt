package gg.aquatic.bot.command

import gg.aquatic.bot.health.HealthCheck
import gg.aquatic.bot.health.HealthProbe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verifyOrder
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.InteractionHook
import net.dv8tion.jda.api.requests.restaction.WebhookMessageCreateAction
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals

class HealthCommandTest {
    @Test
    fun `the interaction is acknowledged before the probes run and answered through the hook`() = runTest {
        val steps = mutableListOf<String>()
        val defer = mockk<ReplyCallbackAction>()
        every { defer.submit() } answers {
            steps += "defer"
            CompletableFuture.completedFuture(mockk<InteractionHook>())
        }
        val followUp = mockk<WebhookMessageCreateAction<Message>>()
        every { followUp.submit() } returns CompletableFuture.completedFuture(mockk<Message>())
        val hook = mockk<InteractionHook>()
        every { hook.sendMessage(any<String>()) } answers {
            steps += "follow-up"
            followUp
        }
        val event = mockk<SlashCommandInteractionEvent>()
        every { event.deferReply(true) } returns defer
        every { event.hook } returns hook
        val check = HealthCheck(
            mapOf("database" to HealthProbe { steps += "probe"; true }),
            probeDispatcher = StandardTestDispatcher(testScheduler),
        )

        HealthCommand(check, { 12L }, "1.2.3").execute(event)

        assertEquals(listOf("defer", "probe", "follow-up"), steps)
        verifyOrder {
            event.deferReply(true)
            hook.sendMessage(match<String> { "ready" in it && "1.2.3" in it })
        }
    }
}
