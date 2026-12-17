package gg.aquatic.bot.verify

import gg.aquatic.bot.license.License
import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.marketplace.MarketplaceProviders
import gg.aquatic.bot.marketplace.link.LinkResult
import gg.aquatic.bot.marketplace.link.PurchaseLinker
import gg.aquatic.bot.marketplace.voxel.VoxelClient
import gg.aquatic.bot.marketplace.voxel.VoxelProvider
import gg.aquatic.bot.privacy.MemberOperations
import gg.aquatic.bot.product.Marketplace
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
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent
import net.dv8tion.jda.api.interactions.InteractionHook
import net.dv8tion.jda.api.interactions.commands.OptionMapping
import net.dv8tion.jda.api.modals.Modal
import net.dv8tion.jda.api.requests.restaction.WebhookMessageCreateAction
import java.time.Clock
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
                form["api_key"] != null -> """"resource":{"id":"38","purchaseValid":true,"purchaseStatus":"Confirmed"},"user":{"id":7}"""
                form["token"] == "proof" -> """"result":{"user":{"id":7}}"""
                form["token"] != null -> """"result":{}"""
                else -> {
                    url = "https://voxel.shop/account/verify-token?service=gg.aquatic.Discord&nonce=${form["nonce"]}&redirect="
                    """"result":{"url":"$url"}"""
                }
            }
            respond("""{"response":{"success":true,$data}}""")
        }
        VoxelClient("sample", HttpClient(engine)).use { client ->
            val providers = MarketplaceProviders(listOf(VoxelProvider(client)))
            val product = mockk<Product> {
                every { id } returns 3L
                every { name } returns "Crates"
            }
            val service = VerifyService(
                providers, { listOf(ListingRef(3, "38")) }, linker, limiter, mockk(), { null }, mockk(),
                { listOf(product) }, mockk(), clock, operations,
            )
            val command = VerifyCommand(providers, service, { emptyList() }, operations, { true })
            val slash = mockk<SlashCommandInteractionEvent>()
            every { slash.guild } returns guild
            every { slash.user } returns member
            every { slash.subcommandName } returns "purchase"
            every { slash.getOption("marketplace") } returns mockk<OptionMapping> { every { asString } returns Marketplace.POLYMART.name }
            every { slash.deferReply(true).submit() } returns CompletableFuture.completedFuture(hook)
            every { slash.hook } returns hook
            val row = slot<ActionRow>()
            every { hook.sendMessageComponents(any<TextDisplay>(), capture(row)) } returns reply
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
            val license = mockk<License> { every { productId } returns 3L }
            coEvery { linker.link(2L, any(), any()) } returns LinkResult.Linked(license)
            val modals = VerifyModals(providers, service, mockk(), operations) { true }
            modals.handle(submit, "")
            assertEquals("Verified. You now have access to Crates.", sent.captured)
            modals.handle(submit, "")
            assertEquals(VerifyText.VOXEL_RETRY, sent.captured)
            coVerify(exactly = 1) { linker.link(2L, match { it.payment.reference == "38-7" }, any()) }
            assertEquals(3, engine.requestHistory.size)
            val fresh = assertNotNull(service.startVoxel(1, 10))
            assertEquals(VerifyText.PROVIDER_DOWN, service.finishVoxel(1, 10, fresh.first, "unknown"))
            verify(exactly = 0) { limiter.fail(any()) }
            assertEquals(5, engine.requestHistory.size)
        }
    }
}
