package gg.aquatic.bot.verify

import gg.aquatic.bot.license.License
import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.marketplace.MarketplaceProviders
import gg.aquatic.bot.marketplace.link.LinkResult
import gg.aquatic.bot.marketplace.link.PurchaseLinker
import gg.aquatic.bot.marketplace.voxel.VoxelClient
import gg.aquatic.bot.marketplace.voxel.VoxelProvider
import gg.aquatic.bot.privacy.MemberOperations
import gg.aquatic.bot.product.Listing
import gg.aquatic.bot.product.ListingCurrency
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.product.Product
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.forms.FormDataContent
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.components.actionrow.ActionRow
import net.dv8tion.jda.api.components.textdisplay.TextDisplay
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.User
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent
import net.dv8tion.jda.api.events.interaction.command.CommandAutoCompleteInteractionEvent
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent
import net.dv8tion.jda.api.interactions.InteractionHook
import net.dv8tion.jda.api.interactions.commands.OptionMapping
import net.dv8tion.jda.api.modals.Modal
import net.dv8tion.jda.api.requests.restaction.WebhookMessageCreateAction
import java.time.Clock
import java.time.OffsetDateTime
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class VoxelDiscordTest {
    private val operations = MemberOperations()
    private val clock = Clock.systemUTC()
    private val limiter = spyk(AttemptLimiter(clock))
    private val linker = mockk<PurchaseLinker>()
    private val guild = mockk<Guild> { every { idLong } returns 1L }
    private val member = mockk<User> { every { idLong } returns 2L }
    private val hook = mockk<InteractionHook>()
    private val reply = mockk<WebhookMessageCreateAction<Message>> {
        every { useComponentsV2() } returns this
        every { setEphemeral(true) } returns this
        every { setAllowedMentions(any()) } returns this
        every { submit() } returns CompletableFuture.completedFuture(null)
    }

    @Test
    fun `without credentials only manual verification is offered`() {
        val command = VerifyCommand(MarketplaceProviders(emptyList()), mockk(), { emptyList() }, operations, { true })
        assertEquals(listOf("manual"), command.data.subcommands.map { it.name })
    }

    @Test
    fun `private Voxel button opens a member bound modal and links exactly once`() = runBlocking {
        var url = ""
        val engine = MockEngine { request ->
            val form = (request.body as FormDataContent).formData
            val data = when {
                form["api_key"] != null -> {
                    assertEquals("38", form["resource_id"])
                    """"resource":{"id":"38","purchaseValid":true,"purchaseStatus":"Confirmed"},"user":{"id":7}"""
                }
                form["token"] == "proof" -> """"result":{"user":{"id":7}}"""
                form["token"] != null -> """"result":{}"""
                else -> {
                    url = "https://voxel.shop/account/verify-token?service=gg.aquatic.Discord&nonce=${form["nonce"]}&redirect=&tok=synthetic"
                    """"result":{"url":"$url"}"""
                }
            }
            respond("""{"response":{"success":true,$data}}""")
        }
        VoxelClient("sample", HttpClient(engine)).use { client ->
            val providers = MarketplaceProviders(listOf(VoxelProvider(client)))
            val now = OffsetDateTime.parse("2026-01-01T00:00:00Z")
            fun listing(id: Int) = Listing(Marketplace.POLYMART, "https://voxel.shop/product/$id", 100, ListingCurrency.USD)
            val product = Product(3, "crates", "Crates", null, null, null, null, ProductStatus.ACTIVE, now, now, listOf(listing(38)))
            val other = product.copy(id = 4, name = "Menus", slug = "menus", listings = listOf(listing(39)))
            var catalog = listOf(other, product)
            val service = VerifyService(
                providers, { listOf(ListingRef(4, "39"), ListingRef(3, "38")) }, linker, limiter, mockk(), { null }, mockk(),
                { catalog }, mockk(), clock, operations,
            )
            val command = VerifyCommand(providers, service, { catalog }, operations, { true })
            val complete = mockk<CommandAutoCompleteInteractionEvent>()
            every { complete.focusedOption.name } returns "product"
            every { complete.focusedOption.value } returns ""
            every { complete.subcommandName } returns "purchase"
            every { complete.getOption("marketplace") } returns mockk<OptionMapping> { every { asString } returns Marketplace.POLYMART.name }
            catalog = listOf(other.copy(status = ProductStatus.ARCHIVED), product, other.copy(id = 5, listings = emptyList()))
            assertEquals(listOf("Crates"), command.complete(complete).map { it.name })
            catalog = listOf(product, other.copy(listings = product.listings))
            assertTrue(command.complete(complete).isEmpty())
            catalog = listOf(other, product)
            val slash = mockk<SlashCommandInteractionEvent>()
            every { slash.guild } returns guild
            every { slash.user } returns member
            every { slash.subcommandName } returns "purchase"
            every { slash.getOption("marketplace") } returns mockk<OptionMapping> { every { asString } returns Marketplace.POLYMART.name }
            every { slash.deferReply(true).submit() } returns CompletableFuture.completedFuture(hook)
            every { slash.hook } returns hook
            val row = slot<ActionRow>()
            every { hook.sendMessageComponents(any<TextDisplay>(), capture(row)) } returns reply
            every { hook.sendMessage(VerifyText.VOXEL_PRODUCT) } returns reply
            every { slash.getOption("product") } returns null
            command.execute(slash)
            every { slash.getOption("product") } returns mockk<OptionMapping> { every { asString } returns "missing" }
            command.execute(slash)
            verify(exactly = 2) { hook.sendMessage(VerifyText.VOXEL_PRODUCT) }
            assertTrue(engine.requestHistory.isEmpty())
            every { slash.getOption("product") } returns mockk<OptionMapping> { every { asString } returns "crates" }
            command.execute(slash)
            verify { reply.useComponentsV2() }
            verify { reply.setEphemeral(true) }
            assertEquals(url, row.captured.buttons.first().url)
            val id = assertNotNull(row.captured.buttons.last().customId)
            val nonce = (VerifyCustomId.parse(id) as VerifyCustomId.Action.Voxel).nonce
            assertEquals(VerifyText.VOXEL_RETRY, service.finishVoxel(1, 3, nonce, "proof"))
            assertEquals(VerifyText.VOXEL_RETRY, service.finishVoxel(4, 2, nonce, "proof"))
            val click = mockk<ButtonInteractionEvent>()
            every { click.componentId } returns id
            every { click.guild } returns guild
            every { click.user } returns member
            val opened = slot<Modal>()
            every { click.replyModal(capture(opened)).submit() } returns CompletableFuture.completedFuture(null)
            VerifyButtons(operations, clock).handle(click, "")
            assertEquals(id, opened.captured.id)
            val submit = mockk<ModalInteractionEvent>()
            every { submit.guild } returns guild
            every { submit.user } returns member
            every { submit.modalId } returns opened.captured.id
            every { submit.deferReply(true).submit() } returns CompletableFuture.completedFuture(hook)
            every { submit.hook } returns hook
            every { submit.getValue("proof")?.asString } returns "proof"
            val sent = slot<String>()
            every { hook.sendMessage(capture(sent)) } returns reply
            val license = mockk<License> {
                every { productId } returns 3L
                every { grants(any(), any()) } returns true
            }
            coEvery { linker.link(2L, any(), any()) } returns LinkResult.Linked(license)
            val modals = VerifyModals(providers, service, mockk(), operations) { true }
            modals.handle(submit, "")
            assertEquals("Verified. You now have access to Crates.", sent.captured)
            modals.handle(submit, "")
            assertEquals(VerifyText.VOXEL_RETRY, sent.captured)
            coVerify(exactly = 1) { linker.link(2L, match { it.payment.reference == "38-7" }, any()) }
            assertEquals(3, engine.requestHistory.size)
            val fresh = assertNotNull(service.startVoxel(1, 10, ListingRef(3, "38")))
            assertEquals(VerifyText.PROVIDER_DOWN, service.finishVoxel(1, 10, fresh.first, "unknown"))
            verify(exactly = 0) { limiter.fail(any()) }
            assertEquals(5, engine.requestHistory.size)

            every { slash.user } returns mockk<User> { every { idLong } returns 11L }
            every { slash.getOption("product") } returns null
            catalog = listOf(other.copy(status = ProductStatus.ARCHIVED), product)
            command.execute(slash)
            val selected = assertNotNull(row.captured.buttons.last().customId)
            val bound = (VerifyCustomId.parse(selected) as VerifyCustomId.Action.Voxel).nonce
            catalog = listOf(other)
            assertEquals(VerifyText.VOXEL_PRODUCT, service.finishVoxel(1, 11, bound, "proof"))
            catalog = listOf(product)
            assertEquals(VerifyText.VOXEL_RETRY, service.finishVoxel(1, 11, bound, "proof"))
            val changed = assertNotNull(service.startVoxel(1, 12, ListingRef(3, "38")))
            catalog = listOf(product.copy(listings = listOf(listing(40))))
            assertEquals(VerifyText.VOXEL_PRODUCT, service.finishVoxel(1, 12, changed.first, "proof"))
            assertEquals(7, engine.requestHistory.size)
        }
    }
}
