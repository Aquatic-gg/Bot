package gg.aquatic.bot.subuser

import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.product.ProductStatus
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.User
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.InteractionHook
import net.dv8tion.jda.api.interactions.commands.OptionMapping
import net.dv8tion.jda.api.requests.restaction.WebhookMessageCreateAction
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction
import java.time.OffsetDateTime
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SubuserCommandTest {
    private val service = mockk<SubuserService>()
    private val catalog = mockk<ProductCatalog>()
    private val event = mockk<SlashCommandInteractionEvent>()
    private val reply = mockk<ReplyCallbackAction>()
    private val hook = mockk<InteractionHook>()
    private val sent = slot<String>()
    private val command = SubuserCommand(service, catalog)

    private fun invoking(subcommand: String, options: Map<String, OptionMapping> = emptyMap(), member: Member? = mockk<Member> { every { idLong } returns CALLER }) {
        every { event.member } returns member
        every { event.deferReply(true) } returns reply
        every { reply.submit() } returns CompletableFuture.completedFuture(hook)
        every { event.subcommandName } returns subcommand
        every { event.getOption(any<String>()) } answers { options[firstArg()] }
        every { event.hook } returns hook
        val action = mockk<WebhookMessageCreateAction<Message>>()
        every { action.submit() } returns CompletableFuture.completedFuture<Message>(null)
        every { hook.sendMessage(capture(sent)) } returns action
        coEvery { catalog.admin("crates") } returns product()
        coEvery { catalog.admin(not("crates")) } returns null
    }

    private fun text(value: String) = mockk<OptionMapping> { every { asString } returns value }

    private fun user(bot: Boolean = false, inGuild: Boolean = true) = mockk<OptionMapping> {
        every { asUser } returns mockk<User> {
            every { isBot } returns bot
            every { idLong } returns OTHER
        }
        every { asMember } returns if (inGuild) mockk<Member>() else null
    }

    private fun product() = Product(
        PRODUCT_ID, "crates", "Crates", null, null, null, null, ProductStatus.ACTIVE,
        OffsetDateTime.now(), OffsetDateTime.now(), emptyList(),
    )

    private fun options(user: OptionMapping = user()) = mapOf("user" to user, "product" to text("crates"))

    @Test
    fun `a bot and a user who is not in the server are refused before anything is read`() = runTest {
        listOf(user(bot = true), user(inGuild = false)).forEach {
            invoking("add", options(it))
            command.execute(event)
            assertEquals("Pick a member of this server who is not a bot.", sent.captured)
        }
        coVerify(exactly = 0) { service.invite(any(), any(), any()) }
        coVerify(exactly = 0) { catalog.admin(any()) }
    }

    @Test
    fun `add reaches the service with the invoking member, the product and the invitee`() = runTest {
        invoking("add", options())
        coEvery { service.invite(CALLER, PRODUCT_ID, OTHER) } returns InviteResult.Invited(1L, "Crates")

        command.execute(event)

        assertTrue(sent.captured.startsWith("Invited <@$OTHER>"), sent.captured)
    }

    @Test
    fun `an invitation whose message may arrive late tells the holder it stays open`() = runTest {
        invoking("add", options())
        coEvery { service.invite(CALLER, PRODUCT_ID, OTHER) } returns InviteResult.DeliveryUnconfirmed(1L, "Crates")

        command.execute(event)

        assertTrue("may arrive late" in sent.captured && "stays open" in sent.captured, sent.captured)
    }

    @Test
    fun `an unknown product answers like a product the member does not hold`() = runTest {
        invoking("add", mapOf("user" to user(), "product" to text("nope")))

        command.execute(event)

        assertEquals("You do not have a license of that product to share.", sent.captured)
        coVerify(exactly = 0) { service.invite(any(), any(), any()) }
    }

    @Test
    fun `remove reports the quota with its numbers`() = runTest {
        invoking("remove", options())
        coEvery { service.remove(CALLER, PRODUCT_ID, OTHER) } returns RemoveResult.QuotaReached(3, 30)

        command.execute(event)

        assertTrue("3 subuser(s)" in sent.captured && "30 days" in sent.captured, sent.captured)
    }

    @Test
    fun `list of a member with nothing shared says so`() = runTest {
        invoking("list")
        coEvery { service.overview(CALLER) } returns SubuserOverview(emptyList(), emptyList())

        command.execute(event)

        assertEquals("You share nothing, and nothing is shared with you.", sent.captured)
    }

    @Test
    fun `a call outside the server is refused`() = runTest {
        invoking("list", member = null)

        command.execute(event)

        assertEquals("This command only works in the server.", sent.captured)
    }

    @Test
    fun `the command is open to members and limited to the server`() {
        assertNull(command.data.defaultPermissions.permissionsRaw)
        assertEquals(setOf("add", "remove", "list"), command.data.subcommands.map { it.name }.toSet())
    }

    private companion object {
        const val CALLER = 10L
        const val OTHER = 20L
        const val PRODUCT_ID = 5L
    }
}
