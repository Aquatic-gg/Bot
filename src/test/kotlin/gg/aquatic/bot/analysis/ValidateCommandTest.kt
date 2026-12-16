package gg.aquatic.bot.analysis

import gg.aquatic.bot.analysis.source.TextSource
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.product.ProductView
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.InteractionHook
import net.dv8tion.jda.api.interactions.commands.OptionMapping
import net.dv8tion.jda.api.requests.restaction.WebhookMessageEditAction
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ValidateCommandTest {
    private val active = ProductView("crates", "Crates", ProductStatus.ACTIVE, emptyList(), null, null)
    private val file = TextSource.Attachment("settings.YML", 10, "https://cdn.discordapp.com/attachments/1/settings.YML")
    private val steps = mutableListOf<String>()
    private val inputs = mutableListOf<TextSource>()

    private fun command(products: suspend () -> List<ProductView> = { listOf(active) }) =
        ValidateCommand(100L, products, { source ->
            inputs += source
            AnalysisInput("input", listOf("count: 3"), false)
        }) { slug, version, path, _ ->
            steps += "$slug/$version/$path"
            "Checked"
        }

    private fun option(value: String) = mockk<OptionMapping>().also { every { it.asString } returns value }

    private fun interaction(guildId: Long): SlashCommandInteractionEvent {
        val guild = mockk<Guild>()
        every { guild.idLong } returns guildId
        val ack = mockk<ReplyCallbackAction>()
        val hook = mockk<InteractionHook>()
        every { ack.submit() } answers {
            steps += "private"
            CompletableFuture.completedFuture(hook)
        }
        val edit = mockk<WebhookMessageEditAction<Message>>()
        every { edit.setAllowedMentions(emptyList()) } returns edit
        every { edit.submit() } returns CompletableFuture.completedFuture(mockk<Message>())
        every { hook.editOriginal(any<String>()) } answers {
            steps += firstArg<String>()
            edit
        }
        val event = mockk<SlashCommandInteractionEvent>()
        every { event.guild } returns guild
        every { event.deferReply(true) } returns ack
        every { event.hook } returns hook
        every { event.getOption("product") } returns option("Crates")
        every { event.getOption("version") } returns option("4.2.0")
        every { event.getOption("path") } returns null
        every { event.getOption("yaml") } returns option("count: 3")
        every { event.getOption("attachment") } returns null
        return event
    }

    @Test
    fun `a private acknowledgement precedes product lookup and preserves raw YAML`() = runTest {
        command {
            steps += "lookup"
            listOf(active)
        }.execute(interaction(100L))
        assertEquals(listOf("private", "lookup", "crates/4.2.0/null", "Checked"), steps)
        assertEquals(TextSource.Pasted("count: 3"), inputs.single())
    }

    @Test
    fun `a different guild gets no config processing`() = runTest {
        command().execute(interaction(200L))
        assertEquals(listOf("private", "Use this command in the community server."), steps)
        assertTrue(inputs.isEmpty())
    }

    @Test
    fun `an attachment selects its filename unless the member supplies a relative path`() = runTest {
        val command = command()
        command.check("crates", "1.0", null, null, file)
        command.check("crates", "2.0", "sub/settings.yml", null, file)
        assertEquals(listOf("crates/1.0/settings.YML", "crates/2.0/sub/settings.yml"), steps)
    }

    @Test
    fun `ambiguous or missing sources and non YAML attachments never start a download`() = runTest {
        val command = command()
        assertContains(command.check("crates", "1.0", null, "count: 3", file), "not both")
        assertContains(command.check("crates", "1.0", null, null, null), "attach")
        assertContains(command.check("crates", "1.0", null, null, file.copy(name = "latest.log")), ".yml")
        assertTrue(inputs.isEmpty())
    }

    @Test
    fun `an archived product cannot trigger a download`() = runTest {
        val command = command { listOf(active.copy(status = ProductStatus.ARCHIVED)) }
        assertContains(command.check("crates", "1.0", null, null, file), "active product")
        assertTrue(inputs.isEmpty())
    }

    @Test
    fun `a slow or failing dependency gives no private details`() = runTest {
        val unavailable = "Validation is unavailable right now. Please try again later."
        assertEquals(unavailable, command { error("private") }.check("crates", "1.0", null, null, file))
        assertEquals(unavailable, command { awaitCancellation() }.check("crates", "1.0", null, null, file))
        assertTrue(inputs.isEmpty())
    }

    @Test
    fun `two occupied slots reject a third command until completion`() = runTest {
        val ready = CompletableDeferred<Unit>()
        val command = command { ready.await(); listOf(active) }
        val first = async(start = CoroutineStart.UNDISPATCHED) { command.check("crates", "1.0", null, null, file) }
        val second = async(start = CoroutineStart.UNDISPATCHED) { command.check("crates", "1.0", null, null, file) }
        assertContains(command.check("crates", "1.0", null, null, file), "busy")
        ready.complete(Unit)
        first.await()
        second.await()
        assertEquals("Checked", command.check("crates", "1.0", null, null, file))
    }
}
