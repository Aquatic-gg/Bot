package gg.aquatic.bot.punishment

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.discord.MemberModeration
import gg.aquatic.bot.discord.ModerationResult
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.product.ProductStatus
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.SelfMember
import net.dv8tion.jda.api.entities.User
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.InteractionHook
import net.dv8tion.jda.api.interactions.commands.OptionMapping
import net.dv8tion.jda.api.requests.restaction.WebhookMessageCreateAction
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PunishCommandTest {
    private val store = mockk<PunishmentStore>()
    private val catalog = mockk<ProductCatalog>()
    private val moderation = mockk<MemberModeration>()
    private val event = mockk<SlashCommandInteractionEvent>()
    private val reply = mockk<ReplyCallbackAction>()
    private val hook = mockk<InteractionHook>()
    private val sent = slot<String>()
    private val command = PunishCommand(PunishmentService(store, moderation), catalog)

    private fun asStaffInvoking(
        options: Map<String, OptionMapping>,
        administrator: Boolean = false,
        outranksTarget: Boolean = true,
        botOutranksTarget: Boolean = true,
    ) {
        every { event.member } returns mockk<Member> {
            every { hasPermission(Permission.MANAGE_SERVER) } returns true
            every { hasPermission(Permission.ADMINISTRATOR) } returns administrator
            every { canInteract(any<Member>()) } returns outranksTarget
            every { idLong } returns STAFF_ID
        }
        every { event.guild } returns mockk<Guild> {
            every { selfMember } returns mockk<SelfMember> { every { canInteract(any<Member>()) } returns botOutranksTarget }
        }
        every { event.deferReply(true) } returns reply
        every { reply.submit() } returns CompletableFuture.completedFuture(hook)
        every { event.getOption(any<String>()) } answers { options[firstArg()] }
        every { event.hook } returns hook
        val action = mockk<WebhookMessageCreateAction<Message>>()
        every { action.submit() } returns CompletableFuture.completedFuture<Message>(null)
        every { hook.sendMessage(capture(sent)) } returns action
        coEvery { catalog.admin("crates") } returns product()
    }

    private fun text(value: String) = mockk<OptionMapping> { every { asString } returns value }

    private fun target(id: Long = TARGET_ID, bot: Boolean = false, administrator: Boolean = false, staff: Boolean = false, inGuild: Boolean = true) =
        mockk<OptionMapping> {
            every { asUser } returns mockk<User> {
                every { isBot } returns bot
                every { idLong } returns id
            }
            every { asMember } returns if (inGuild) {
                mockk<Member> {
                    every { hasPermission(Permission.ADMINISTRATOR) } returns administrator
                    every { hasPermission(Permission.MANAGE_SERVER) } returns (staff || administrator)
                }
            } else {
                null
            }
        }

    private fun product() = Product(
        PRODUCT_ID, "crates", "Crates", null, null, null, null, ProductStatus.ACTIVE,
        OffsetDateTime.now(), OffsetDateTime.now(), emptyList(),
    )

    private fun options(type: String, vararg more: Pair<String, OptionMapping>, reason: String = "because tests", user: OptionMapping = target()) =
        mapOf("user" to user, "type" to text(type), "reason" to text(reason)) + more

    private fun created(type: PunishmentType) =
        PunishResult.Created(Punishment(7, TARGET_ID, type, null, Instant.EPOCH, null, null, null), 2)

    @Test
    fun `the product option warns that a mute applies to the whole server`() {
        val description = command.data.options.single { it.name == "product" }.description
        assertTrue("Discord timeouts affect the whole server" in description)
        assertTrue(description.length in 1..100)
    }

    @Test
    fun `a member without Manage Server is refused privately and nothing is written`() = runTest {
        every { event.member } returns mockk<Member> { every { hasPermission(Permission.MANAGE_SERVER) } returns false }
        every { event.reply(any<String>()) } returns reply
        every { reply.setEphemeral(true) } returns reply
        every { reply.submit() } returns CompletableFuture.completedFuture(hook)

        command.execute(event)

        verify(exactly = 0) { event.deferReply(any<Boolean>()) }
        coVerify(exactly = 0) { store.create(any(), any(), any(), any()) }
    }

    @Test
    fun `yourself, bots, administrators and a reason outside 3 to 500 characters are refused before anything is written`() = runTest {
        val refused = listOf(
            "You cannot punish yourself." to options("WARN", user = target(id = STAFF_ID)),
            "Bots cannot be punished." to options("WARN", user = target(bot = true)),
            "Members with the Administrator permission cannot be punished." to options("BLACKLIST", user = target(administrator = true)),
            "The reason must be 3 to 500 characters." to options("WARN", reason = "ab"),
            "The reason must be 3 to 500 characters." to options("WARN", reason = "a".repeat(501)),
        )
        for ((answer, given) in refused) {
            asStaffInvoking(given)
            command.execute(event)
            assertEquals(answer, sent.captured)
        }
        coVerify(exactly = 0) { store.create(any(), any(), any(), any()) }
    }

    @Test
    fun `a mute needs a duration of at most 28 days and a member who is in the server`() = runTest {
        val refused = listOf(
            "A mute needs a duration." to options("MUTE"),
            "A mute lasts 28 days at most, the longest timeout Discord allows." to options("MUTE", "duration" to text("29d")),
            "A mute lasts 28 days at most, the longest timeout Discord allows." to options("MUTE", "duration" to text("5w")),
            "That member is not in the server, so they cannot be muted." to options("MUTE", "duration" to text("1d"), user = target(inGuild = false)),
        )
        for ((answer, given) in refused) {
            asStaffInvoking(given)
            command.execute(event)
            assertEquals(answer, sent.captured)
        }
        coVerify(exactly = 0) { store.create(any(), any(), any(), any()) }
        coVerify(exactly = 0) { moderation.timeout(any(), any(), any()) }
    }

    @Test
    fun `staff can be punished by an administrator only`() = runTest {
        val staffTarget = options("BLACKLIST", user = target(staff = true))
        asStaffInvoking(staffTarget)
        command.execute(event)
        assertEquals("Only an administrator can punish staff.", sent.captured)
        coVerify(exactly = 0) { store.create(any(), any(), any(), any()) }

        asStaffInvoking(staffTarget, administrator = true)
        coEvery { store.create(any(), any(), any(), any()) } returns created(PunishmentType.BLACKLIST)
        command.execute(event)
        coVerify(exactly = 1) { store.create(any(), any(), any(), any()) }
    }

    @Test
    fun `a mute is refused when the invoker or the bot does not outrank the member, and nothing is written`() = runTest {
        val mute = options("MUTE", "duration" to text("1d"))
        asStaffInvoking(mute, outranksTarget = false)
        command.execute(event)
        assertEquals("You cannot mute a member whose highest role is not below yours.", sent.captured)

        asStaffInvoking(mute, botOutranksTarget = false)
        command.execute(event)
        assertEquals("The bot's highest role is not above that member's, so it cannot time them out.", sent.captured)

        coVerify(exactly = 0) { store.create(any(), any(), any(), any()) }
        coVerify(exactly = 0) { moderation.timeout(any(), any(), any()) }
    }

    @Test
    fun `a mute of exactly 28 days is recorded first, then the timeout is set`() = runTest {
        asStaffInvoking(options("MUTE", "duration" to text("4w")))
        val request = slot<PunishmentRequest>()
        coEvery { store.create(any(), any(), capture(request), any()) } returns created(PunishmentType.MUTE)
        coEvery { store.remainingMute(TARGET_ID) } returns Duration.ofDays(28)
        coEvery { moderation.timeout(TARGET_ID, Duration.ofDays(28), any()) } returns ModerationResult.Applied

        command.execute(event)

        assertEquals(PunishmentRequest(TARGET_ID, PunishmentType.MUTE, null, Duration.ofDays(28), null), request.captured)
        assertTrue("Discord timeout updated for all active mutes" in sent.captured, sent.captured)
    }

    @Test
    fun `a timeout Discord refuses is reported to staff and the recorded mute stays`() = runTest {
        asStaffInvoking(options("MUTE", "duration" to text("1d")))
        coEvery { store.create(any(), any(), any(), any()) } returns created(PunishmentType.MUTE)
        coEvery { store.remainingMute(TARGET_ID) } returns Duration.ofDays(1)
        coEvery { moderation.timeout(any(), any(), any()) } returns ModerationResult.Denied("the bot lacks the Moderate Members permission")

        command.execute(event)

        assertTrue("Discord timeout update failed (the bot lacks the Moderate Members permission)" in sent.captured, sent.captured)
        assertTrue("#7" in sent.captured, sent.captured)
    }

    @Test
    fun `a pardon with a remaining mute reports the guild update without promising a lift`() = runTest {
        preparePardon(ModerationResult.Applied)

        PardonCommand(PunishmentService(store, moderation)).execute(event)

        assertEquals("Pardoned MUTE #7 of <@222>. Discord timeout updated for all active mutes.", sent.captured)
        verify { event.deferReply(true) }
    }

    @Test
    fun `a refused replacement timeout does not advise staff to lift another mute`() = runTest {
        preparePardon(ModerationResult.Denied("permission missing"))

        PardonCommand(PunishmentService(store, moderation)).execute(event)

        assertEquals("Pardoned MUTE #7 of <@222>. Discord timeout update failed (permission missing). Check all active mutes.", sent.captured)
    }

    private fun preparePardon(result: ModerationResult) {
        val id = mockk<OptionMapping> { every { asLong } returns 7L }
        asStaffInvoking(mapOf("id" to id, "reason" to text("appeal accepted")))
        val pardoned = PunishResult.Pardoned(created(PunishmentType.MUTE).punishment, 0)
        coEvery { store.pardon(Actor.Staff(STAFF_ID), any(), 7) } returns pardoned
        coEvery { store.remainingMute(TARGET_ID) } returns Duration.ofHours(2)
        coEvery { moderation.timeout(TARGET_ID, Duration.ofHours(2), any()) } returns result
    }

    @Test
    fun `a warn and a ticket ban never reach Discord moderation`() = runTest {
        for (type in listOf(PunishmentType.WARN, PunishmentType.TICKET_BAN)) {
            asStaffInvoking(options(type.name))
            coEvery { store.create(any(), any(), any(), any()) } returns created(type)
            command.execute(event)
        }
        coVerify(exactly = 0) { moderation.timeout(any(), any(), any()) }
    }

    @Test
    fun `a blacklist with a payment reaches the store with the invoking member and the payment`() = runTest {
        asStaffInvoking(options("BLACKLIST", "marketplace" to text("BUILTBYBIT"), "payment-ref" to text("pay_42"), "product" to text("crates")))
        val actor = slot<Actor>()
        val request = slot<PunishmentRequest>()
        coEvery { store.create(capture(actor), any(), capture(request), any()) } returns created(PunishmentType.BLACKLIST)

        command.execute(event)

        assertEquals(Actor.Staff(STAFF_ID), actor.captured)
        assertEquals(PaymentRef(Marketplace.BUILTBYBIT, "pay_42"), request.captured.payment)
        assertEquals(PRODUCT_ID, request.captured.productId)
        assertTrue("2 subuser(s)" in sent.captured, sent.captured)
    }

    @Test
    fun `a payment added to a blacklist that was already active says so, and one that was known says only already active`() = runTest {
        asStaffInvoking(options("BLACKLIST", "marketplace" to text("BUILTBYBIT"), "payment-ref" to text("pay_42")))
        coEvery { store.create(any(), any(), any(), any()) } returns PunishResult.PaymentAdded(7)

        command.execute(event)

        assertTrue("payment was added" in sent.captured, sent.captured)

        coEvery { store.create(any(), any(), any(), any()) } returns PunishResult.AlreadyActive(7)

        command.execute(event)

        assertTrue("already has this punishment active" in sent.captured, sent.captured)
    }

    @Test
    fun `a malformed payment, half a payment, a payment on another type and an unknown product are refused`() = runTest {
        val format = "A payment reference is 1 to 64 letters, digits, underscores or dashes."
        val both = "Give both the marketplace and the payment reference."
        val refused = listOf(
            format to options("BLACKLIST", "marketplace" to text("BUILTBYBIT"), "payment-ref" to text("a b")),
            format to options("BLACKLIST", "marketplace" to text("BUILTBYBIT"), "payment-ref" to text("x".repeat(65))),
            both to options("BLACKLIST", "marketplace" to text("BUILTBYBIT")),
            both to options("BLACKLIST", "payment-ref" to text("pay")),
            "A payment can only be blacklisted with the blacklist type." to
                options("WARN", "marketplace" to text("BUILTBYBIT"), "payment-ref" to text("pay")),
            "Unknown product." to options("BLACKLIST", "product" to text("missing")),
        )
        for ((answer, given) in refused) {
            asStaffInvoking(given)
            coEvery { catalog.admin("missing") } returns null
            command.execute(event)
            assertEquals(answer, sent.captured)
        }
        coVerify(exactly = 0) { store.create(any(), any(), any(), any()) }
    }

    private companion object {
        const val STAFF_ID = 111L
        const val TARGET_ID = 222L
        const val PRODUCT_ID = 5L
    }
}
