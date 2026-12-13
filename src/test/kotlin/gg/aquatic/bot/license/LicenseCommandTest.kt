package gg.aquatic.bot.license

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.product.Change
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

class LicenseCommandTest {
    private val service = mockk<LicenseService>()
    private val catalog = mockk<ProductCatalog>()
    private val event = mockk<SlashCommandInteractionEvent>()
    private val reply = mockk<ReplyCallbackAction>()
    private val hook = mockk<InteractionHook>()
    private val sent = slot<String>()
    private val command = LicenseCommand(service, catalog)

    private fun asStaffInvoking(subcommand: String, options: Map<String, OptionMapping>) {
        every { event.member } returns mockk<Member> {
            every { hasPermission(Permission.MANAGE_SERVER) } returns true
            every { idLong } returns STAFF_ID
        }
        every { event.deferReply(true) } returns reply
        every { reply.submit() } returns CompletableFuture.completedFuture(hook)
        every { event.subcommandName } returns subcommand
        every { event.getOption(any<String>()) } answers { options[firstArg()] }
        every { event.hook } returns hook
        every { event.guild } returns mockk<Guild>()
        val action = mockk<WebhookMessageCreateAction<Message>>()
        every { action.submit() } returns CompletableFuture.completedFuture<Message>(null)
        every { hook.sendMessage(capture(sent)) } returns action
        coEvery { catalog.admin("crates") } returns product()
    }

    private fun text(value: String) = mockk<OptionMapping> { every { asString } returns value }

    private fun member(bot: Boolean = false) = mockk<OptionMapping> {
        every { asUser } returns mockk<User> {
            every { isBot } returns bot
            every { idLong } returns HOLDER_ID
        }
    }

    private fun number(value: Long) = mockk<OptionMapping> { every { asLong } returns value }

    private fun product() = Product(
        PRODUCT_ID, "crates", "Crates", null, null, null, null, ProductStatus.ACTIVE,
        OffsetDateTime.now(), OffsetDateTime.now(), emptyList(),
    )

    private fun options(reason: String = "because tests", vararg more: Pair<String, OptionMapping>): Map<String, OptionMapping> =
        mapOf("user" to member(), "product" to text("crates"), "reason" to text(reason)) + more

    @Test
    fun `a member without Manage Server is refused privately and nothing is read or written`() = runTest {
        every { event.member } returns mockk<Member> { every { hasPermission(Permission.MANAGE_SERVER) } returns false }
        every { event.reply(any<String>()) } returns reply
        every { reply.setEphemeral(true) } returns reply
        every { reply.submit() } returns CompletableFuture.completedFuture(hook)

        command.execute(event)

        verify(exactly = 1) { reply.setEphemeral(true) }
        verify(exactly = 0) { event.deferReply(any<Boolean>()) }
        coVerify(exactly = 0) { catalog.admin(any()) }
        coVerify(exactly = 0) { service.revoke(any(), any(), any(), any()) }
    }

    @Test
    fun `a reason of 2 characters or of 501 is refused, 3 and 500 are accepted`() = runTest {
        coEvery { service.revoke(any(), any(), any(), any()) } returns LicenseResult.NothingToRevoke

        listOf("ab" to false, "abc" to true, "a".repeat(500) to true, "a".repeat(501) to false, "   ab   " to false).forEach { (reason, accepted) ->
            asStaffInvoking("revoke", options(reason))
            command.execute(event)
            if (accepted) assertTrue("left to revoke" in sent.captured, "'$reason' must be accepted: ${sent.captured}")
            else assertEquals("The reason must be 3 to 500 characters.", sent.captured)
        }
        coVerify(exactly = 2) { service.revoke(any(), any(), any(), any()) }
    }

    @Test
    fun `grant reaches the service with the invoking member, the parsed reason and the duration`() = runTest {
        asStaffInvoking("grant", options("  trial for a partner  ", "duration" to text("30d")))
        val actor = slot<Actor>()
        val reason = slot<Reason>()
        val duration = slot<Duration>()
        val license = License(1L, PRODUCT_ID, HOLDER_ID, LicenseSource.MANUAL, LicenseStatus.ACTIVE, Instant.parse("2026-02-01T00:00:00Z"), false)
        coEvery { service.grant(capture(actor), capture(reason), PRODUCT_ID, HOLDER_ID, capture(duration)) } returns LicenseResult.Granted(license)

        command.execute(event)

        assertEquals(Actor.Staff(STAFF_ID), actor.captured)
        assertEquals("trial for a partner", reason.captured.text)
        assertEquals(Duration.ofDays(30), duration.captured)
        assertTrue(sent.captured.startsWith("Granted <@$HOLDER_ID>"), sent.captured)
    }

    @Test
    fun `staff cannot grant or extend their own license and the service is never reached`() = runTest {
        val self = mockk<OptionMapping> {
            every { asUser } returns mockk<User> {
                every { isBot } returns false
                every { idLong } returns STAFF_ID
            }
        }
        listOf("grant", "extend").forEach { subcommand ->
            asStaffInvoking(subcommand, options("because", "user" to self, "duration" to text("7d")))

            command.execute(event)

            assertEquals("You cannot grant or extend your own license; ask another staff member.", sent.captured)
        }
        coVerify(exactly = 0) { service.grant(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { service.extend(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `grant without a duration has no expiry`() = runTest {
        asStaffInvoking("grant", options())
        coEvery { service.grant(any(), any(), PRODUCT_ID, HOLDER_ID, null) } returns
            LicenseResult.Granted(License(1L, PRODUCT_ID, HOLDER_ID, LicenseSource.MANUAL, LicenseStatus.ACTIVE, null, false))

        command.execute(event)

        assertTrue("with no expiry" in sent.captured, sent.captured)
    }

    @Test
    fun `a malformed or out of range duration never reaches the service`() = runTest {
        listOf("30", "0h", "3651d", "1y", "soon").forEach { raw ->
            asStaffInvoking("grant", options("because", "duration" to text(raw)))
            command.execute(event)
            assertTrue(sent.captured.startsWith("The duration must look like"), "'$raw': ${sent.captured}")
        }
        asStaffInvoking("extend", options("because", "duration" to text("forever")))
        command.execute(event)
        assertTrue(sent.captured.startsWith("The duration must look like"))
        coVerify(exactly = 0) { service.grant(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { service.extend(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a bot is refused as the license holder`() = runTest {
        asStaffInvoking("revoke", options() + ("user" to member(bot = true)))

        command.execute(event)

        assertEquals("Pick a member who is not a bot.", sent.captured)
        coVerify(exactly = 0) { service.revoke(any(), any(), any(), any()) }
    }

    @Test
    fun `an unknown product is answered and nothing is written`() = runTest {
        asStaffInvoking("revoke", options())
        coEvery { catalog.admin("crates") } returns null

        command.execute(event)

        assertEquals("Unknown product.", sent.captured)
        coVerify(exactly = 0) { service.revoke(any(), any(), any(), any()) }
    }

    @Test
    fun `a refusal of the service is answered in words`() = runTest {
        asStaffInvoking("extend", options("because", "duration" to text("7d")))
        coEvery { service.extend(any(), any(), PRODUCT_ID, HOLDER_ID, Duration.ofDays(7)) } returns LicenseResult.NoExpiry

        command.execute(event)

        assertTrue("does not expire" in sent.captured, sent.captured)
    }

    @Test
    fun `policy passes only the given settings and refuses values out of bounds`() = runTest {
        asStaffInvoking("policy", mapOf("product" to text("crates"), "reason" to text("because"), "grace-hours" to number(48), "subuser-limit" to number(3)))
        val patch = slot<AccessPolicyPatch>()
        coEvery { service.setPolicy(any(), any(), PRODUCT_ID, capture(patch)) } returns AccessPolicyChange.Changed(AccessPolicy(graceHours = 48, subuserLimit = 3))

        command.execute(event)

        assertEquals(AccessPolicyPatch(graceHours = 48, subuserLimit = 3), patch.captured)
        assertEquals(Change.Keep, patch.captured.subuserRoleId)
        assertTrue(sent.captured.startsWith("Updated the access policy"), sent.captured)

        asStaffInvoking("policy", mapOf("product" to text("crates"), "reason" to text("because"), "grace-hours" to number(721)))
        command.execute(event)
        assertEquals("Grace must be 0 to 720 hours.", sent.captured)

        asStaffInvoking("policy", mapOf("product" to text("crates"), "reason" to text("because"), "swap-window-days" to number(0)))
        command.execute(event)
        assertTrue(sent.captured.startsWith("The swap window must be"), sent.captured)
        coVerify(exactly = 1) { service.setPolicy(any(), any(), any(), any()) }
    }

    @Test
    fun `policy with no setting is refused`() = runTest {
        asStaffInvoking("policy", mapOf("product" to text("crates"), "reason" to text("because")))

        command.execute(event)

        assertTrue(sent.captured.startsWith("Nothing to change"), sent.captured)
        coVerify(exactly = 0) { service.setPolicy(any(), any(), any(), any()) }
    }

    @Test
    fun `the patch clears the subuser role and keeps untouched fields`() {
        val before = AccessPolicy(graceHours = 5, subuserRoleId = 900L, subuserLimit = 2)

        val after = AccessPolicyPatch(subuserRoleId = Change.To(null), swapLimit = 7).applyTo(before)

        assertEquals(AccessPolicy(graceHours = 5, subuserRoleId = null, subuserLimit = 2, swapLimit = 7), after)
        assertEquals(before, AccessPolicyPatch().applyTo(before))
    }

    private companion object {
        const val STAFF_ID = 111L
        const val HOLDER_ID = 222L
        const val PRODUCT_ID = 5L
    }
}
