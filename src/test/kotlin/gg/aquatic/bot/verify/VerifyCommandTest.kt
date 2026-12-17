package gg.aquatic.bot.verify

import gg.aquatic.bot.marketplace.MarketplaceProviders
import gg.aquatic.bot.marketplace.builtbybit.BuiltByBitClient
import gg.aquatic.bot.marketplace.builtbybit.BuiltByBitProvider
import gg.aquatic.bot.privacy.MemberOperations
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.testkit.OperationBarrier
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.User
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.InteractionHook
import net.dv8tion.jda.api.interactions.commands.OptionMapping
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class VerifyCommandTest {
    private val operations = MemberOperations()
    private val availability = OperationBarrier()
    private val command = VerifyCommand(MarketplaceProviders(emptyList()), mockk(), { emptyList() }, operations, {
        availability.pause()
        true
    })

    private fun event(subcommand: String) = mockk<SlashCommandInteractionEvent> {
        every { guild } returns mockk<Guild>()
        every { user } returns mockk<User> { every { idLong } returns 7L }
        every { subcommandName } returns subcommand
        every { getOption(any<String>()) } returns mockk<OptionMapping> { every { asString } returns Marketplace.BUILTBYBIT.name }
    }

    @Test
    fun `without oauth purchase still opens the transaction modal`() = runTest {
        val provider = BuiltByBitProvider(BuiltByBitClient(mockk(), "test"))
        val registry = MarketplaceProviders(listOf(provider))
        val disabled = VerifyCommand(registry, mockk(), { emptyList() }, operations, { true })
        val event = event("purchase")
        every { event.replyModal(any()).submit() } returns CompletableFuture.completedFuture(null)
        disabled.execute(event)
        verify { event.replyModal(match { it.components.size == 2 }) }
    }

    @Test
    fun `manual proof admission protects availability and acknowledgement waits`() = runTest {
        val event = event("manual")
        val ack = mockk<ReplyCallbackAction>()
        val submitted = CompletableDeferred<Unit>()
        val pending = CompletableFuture<InteractionHook>()
        every { event.deferReply(true) } returns ack
        every { ack.submit() } answers {
            submitted.complete(Unit)
            pending
        }
        val work = async { command.execute(event) }
        availability.awaitEntry()
        assertNull(operations.beginErasure(7L))
        availability.release()
        submitted.await()
        verify { ack.submit() }
        assertNull(operations.beginErasure(7L))
        work.cancelAndJoin()
        assertNotNull(operations.beginErasure(7L)).close()
    }

    @Test
    fun `asking for a blank purchase modal does not block erasure`() = runTest {
        val work = async { command.execute(event("purchase")) }
        availability.awaitEntry()
        assertNotNull(operations.beginErasure(7L)).close()
        work.cancelAndJoin()
    }
}
