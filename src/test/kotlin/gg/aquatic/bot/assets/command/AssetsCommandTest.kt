package gg.aquatic.bot.assets.command

import gg.aquatic.bot.assets.AssetStore
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals

class AssetsCommandTest {
    private val store = mockk<AssetStore>()
    private val command = AssetsCommand(store, { emptyList() })

    @Test
    fun `the command is guild only and its product option is the only input`() {
        assertEquals(setOf(InteractionContextType.GUILD), command.data.contexts)
        assertEquals(listOf("product"), command.data.options.map { it.name })
    }

    @Test
    fun `outside a server the member gets a private refusal and nothing is read`() = runTest {
        val reply = mockk<ReplyCallbackAction>()
        val event = mockk<SlashCommandInteractionEvent> {
            every { guild } returns null
            every { reply(any<String>()) } returns reply
        }
        every { reply.setEphemeral(true) } returns reply
        every { reply.submit() } returns CompletableFuture.completedFuture(null)
        command.execute(event)
        verify { event.reply(AssetText.NOT_IN_SERVER) }
        verify { reply.setEphemeral(true) }
        confirmVerified(store)
    }
}
