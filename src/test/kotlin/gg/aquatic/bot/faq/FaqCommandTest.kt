package gg.aquatic.bot.faq

import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.product.ProductView
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.InteractionHook
import net.dv8tion.jda.api.interactions.commands.OptionMapping
import net.dv8tion.jda.api.requests.restaction.WebhookMessageCreateAction
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Timeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FaqCommandTest {
    private val entry = FaqEntry("license-role", "general", "How long until my role appears?", "A few minutes.")
    private val crates = FaqEntry("crates-reload", "crates", "How do I reload crates?", "Run the reload command.")
    private val catalog = FaqCatalog(listOf(entry, crates))

    private class Harness(val event: SlashCommandInteractionEvent) {
        val reply = slot<MessageCreateData>()
        val action = mockk<ReplyCallbackAction>()
        val ephemeral = mutableListOf<Boolean>()
        val followUps = mutableListOf<String>()
    }

    private fun option(value: String?, flag: Boolean? = null): OptionMapping? {
        if (value == null && flag == null) return null
        val mapping = mockk<OptionMapping>()
        if (value != null) every { mapping.asString } returns value
        if (flag != null) every { mapping.asBoolean } returns flag
        return mapping
    }

    private fun harness(question: String, public: Boolean? = null, staff: Boolean = false): Harness {
        val event = mockk<SlashCommandInteractionEvent>()
        val h = Harness(event)
        every { event.getOption("question") } returns option(question)
        every { event.getOption("public") } returns option(null, public)
        val member = mockk<Member>()
        every { member.hasPermission(Permission.MANAGE_SERVER) } returns staff
        every { event.member } returns member
        every { event.reply(capture(h.reply)) } returns h.action
        every { event.reply(any<String>()) } answers {
            val plain = mockk<ReplyCallbackAction>()
            every { plain.setEphemeral(any()) } answers { h.ephemeral += firstArg<Boolean>(); plain }
            every { plain.submit() } returns CompletableFuture.completedFuture(mockk<InteractionHook>())
            plain
        }
        every { h.action.setEphemeral(any()) } answers { h.ephemeral += firstArg<Boolean>(); h.action }
        every { h.action.submit() } returns CompletableFuture.completedFuture(mockk<InteractionHook>())
        val hook = mockk<InteractionHook>()
        val followUp = mockk<WebhookMessageCreateAction<Message>>()
        every { followUp.setEphemeral(true) } returns followUp
        every { followUp.submit() } returns CompletableFuture.completedFuture<Message>(null)
        every { hook.sendMessage(any<String>()) } answers { h.followUps += firstArg<String>(); followUp }
        every { event.hook } returns hook
        return h
    }

    private fun command(
        dispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
        products: suspend () -> List<ProductView> = { emptyList() },
    ) = FaqCommand(catalog, products, dispatcher)

    private fun view(slug: String, name: String) = ProductView(slug, name, ProductStatus.ACTIVE, emptyList(), null, null)

    @Test
    fun `the default answer is ephemeral and mentions nobody`() = runTest {
        val h = harness(entry.id)

        command().execute(h.event)

        assertEquals(listOf(true), h.ephemeral)
        assertTrue(h.reply.captured.allowedMentions.isEmpty())
        assertTrue("A few minutes." in h.reply.captured.content)
    }

    @Test
    fun `a non staff member asking for public still gets it ephemeral and a note`() = runTest {
        val h = harness(entry.id, public = true, staff = false)

        command().execute(h.event)

        assertEquals(listOf(true), h.ephemeral)
        assertTrue(h.followUps.single().contains("staff"))
    }

    @Test
    fun `staff asking for public posts it for everyone`() = runTest {
        val h = harness(entry.id, public = true, staff = true)

        command().execute(h.event)

        assertEquals(listOf(false), h.ephemeral)
        assertTrue(h.followUps.isEmpty())
    }

    @Test
    fun `the exact question text resolves the entry`() = runTest {
        val h = harness("how long until MY role appears?")

        command().execute(h.event)

        assertTrue("A few minutes." in h.reply.captured.content)
    }

    @Test
    fun `unknown text gets a private no match line`() = runTest {
        val h = harness("nothing like it")

        command().execute(h.event)

        assertEquals(listOf(true), h.ephemeral)
        verify(exactly = 1) { h.event.reply("No FAQ entry matches, pick one from the list.") }
        assertTrue(!h.reply.isCaptured)
    }

    @Test
    fun `product choices offer General and the active products that have entries`() = runTest {
        val choices = command(products = { listOf(view("crates", "Aquatic Crates"), view("empty", "No Entries")) }).productChoices("")

        assertEquals(listOf("General" to "general", "Aquatic Crates" to "crates"), choices.map { it.name to it.asString })
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    fun `product choices fall back to the faq slugs after two seconds when the lookup never answers`() = runTest {
        val release = CountDownLatch(1)
        try {
            val choices = command(Dispatchers.IO) { release.await(30, TimeUnit.SECONDS); emptyList() }.productChoices("")

            assertEquals(listOf("crates", "general"), choices.map { it.asString })
            assertEquals(2_000L, testScheduler.currentTime)
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `product choices fall back to the faq slugs when the lookup fails`() = runTest {
        val choices = command { error("db down") }.productChoices("gen")

        assertEquals(listOf("general"), choices.map { it.asString })
    }

    @Test
    fun `question choices filter by the product only when it is a known faq product`() {
        val command = command()

        assertEquals(listOf("crates-reload"), command.questionChoices("crates", "").map { it.asString })
        assertEquals(listOf("crates-reload", "license-role"), command.questionChoices("Aqu", "").map { it.asString }.sorted())
    }
}
