package gg.aquatic.bot.product

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.Reason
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
import net.dv8tion.jda.api.entities.Role
import net.dv8tion.jda.api.entities.SelfMember
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.InteractionHook
import net.dv8tion.jda.api.interactions.commands.OptionMapping
import net.dv8tion.jda.api.requests.restaction.WebhookMessageCreateAction
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction
import java.time.OffsetDateTime
import java.util.EnumSet
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProductCommandTest {
    private val service = mockk<ProductService>()
    private val catalog = mockk<ProductCatalog>()
    private val event = mockk<SlashCommandInteractionEvent>()
    private val reply = mockk<ReplyCallbackAction>()
    private val hook = mockk<InteractionHook>()
    private val self = mockk<SelfMember>()
    private val sent = slot<String>()

    private fun staff(): Member = mockk<Member>().also {
        every { it.hasPermission(Permission.MANAGE_SERVER) } returns true
        every { it.idLong } returns STAFF_ID
    }

    private fun asStaffInvoking(subcommand: String, options: Map<String, OptionMapping>, group: String? = null) {
        every { event.member } returns staff()
        every { event.deferReply(true) } returns reply
        every { reply.submit() } returns CompletableFuture.completedFuture(hook)
        every { event.subcommandName } returns subcommand
        every { event.subcommandGroup } returns group
        every { event.getOption(any<String>()) } answers { options[firstArg()] }
        every { event.hook } returns hook
        every { event.guild } returns mockk<Guild> { every { selfMember } returns self }
        val action = mockk<WebhookMessageCreateAction<Message>>()
        every { action.submit() } returns CompletableFuture.completedFuture<Message>(null)
        every { hook.sendMessage(capture(sent)) } returns action
    }

    private fun text(value: String) = mockk<OptionMapping> { every { asString } returns value }

    private fun role(
        public: Boolean = false,
        managed: Boolean = false,
        id: Long = ROLE_ID,
        canInteract: Boolean = true,
        permissions: Set<Permission> = emptySet(),
    ): Role =
        mockk<Role>().also {
            every { it.isPublicRole } returns public
            every { it.isManaged } returns managed
            every { it.idLong } returns id
            every { it.permissions } returns EnumSet.noneOf(Permission::class.java).apply { addAll(permissions) }
            every { self.canInteract(it) } returns canInteract
        }

    private fun invoker(manageRoles: Boolean = true, outranks: Boolean = true): Member = mockk<Member>().also {
        every { it.hasPermission(Permission.MANAGE_ROLES) } returns manageRoles
        every { it.canInteract(any<Role>()) } returns outranks
    }

    private fun roleOption(role: Role) = mockk<OptionMapping> { every { asRole } returns role }

    private fun product(slug: String = "my-plugin") = Product(
        1L, slug, "My Plugin", null, null, null, null, ProductStatus.ACTIVE,
        OffsetDateTime.now(), OffsetDateTime.now(), emptyList(),
    )

    @Test
    fun `a member without Manage Server is refused privately and nothing is read or written`() = runTest {
        every { event.member } returns mockk<Member> { every { hasPermission(Permission.MANAGE_SERVER) } returns false }
        every { event.reply(any<String>()) } returns reply
        every { reply.setEphemeral(true) } returns reply
        every { reply.submit() } returns CompletableFuture.completedFuture(hook)

        ProductCommand(service, catalog).execute(event)

        verify(exactly = 1) { reply.setEphemeral(true) }
        verify(exactly = 0) { event.deferReply(any<Boolean>()) }
        coVerify(exactly = 0) { catalog.adminList() }
        coVerify(exactly = 0) { service.create(any(), any(), any()) }
        coVerify(exactly = 0) { service.archive(any(), any(), any()) }
    }

    @Test
    fun `add reaches the service with the invoking member, the parsed reason and the validated input`() = runTest {
        asStaffInvoking(
            "add",
            mapOf("slug" to text(" my-plugin "), "name" to text("My Plugin"), "reason" to text("  new release  "), "version-source" to text("https://example.com/v")),
        )
        val actor = slot<Actor>()
        val reason = slot<Reason>()
        val input = slot<ProductInput>()
        coEvery { service.create(capture(actor), capture(reason), capture(input)) } returns ProductResult.Ok(product())

        ProductCommand(service, catalog).execute(event)

        assertEquals(Actor.Staff(STAFF_ID), actor.captured)
        assertEquals("new release", reason.captured.text)
        assertEquals("my-plugin", input.captured.slug)
        assertEquals("https://example.com/v", input.captured.versionSource)
        assertNull(input.captured.discordRoleId)
        assertEquals("Added `my-plugin`.", sent.captured)
    }

    @Test
    fun `an invalid slug is answered with the rule and never reaches the service`() = runTest {
        asStaffInvoking("add", mapOf("slug" to text("Bad Slug"), "name" to text("X"), "reason" to text("because")))

        ProductCommand(service, catalog).execute(event)

        assertTrue(sent.captured.startsWith("The slug must be"))
        coVerify(exactly = 0) { service.create(any(), any(), any()) }
    }

    @Test
    fun `a rejection of the service is answered in words`() = runTest {
        asStaffInvoking("remove", mapOf("slug" to text("gone"), "reason" to text("cleanup")))
        coEvery { service.archive(any(), any(), "gone") } returns ProductResult.Rejected(ProductError.NotFound("gone"))

        ProductCommand(service, catalog).execute(event)

        assertEquals("Unknown product `gone`.", sent.captured)
    }

    @Test
    fun `a reason that is too short is refused before any write`() = runTest {
        asStaffInvoking("remove", mapOf("slug" to text("gone"), "reason" to text("x")))

        ProductCommand(service, catalog).execute(event)

        assertEquals("The reason must be 3 to 500 characters.", sent.captured)
        coVerify(exactly = 0) { service.archive(any(), any(), any()) }
    }

    @Test
    fun `a role the guard rejects stops the add before the service`() = runTest {
        asStaffInvoking(
            "add",
            mapOf("slug" to text("my-plugin"), "name" to text("My Plugin"), "reason" to text("new"), "role" to roleOption(role(managed = true))),
        )

        ProductCommand(service, catalog).execute(event)

        assertTrue(sent.captured.contains("managed by an integration"))
        coVerify(exactly = 0) { service.create(any(), any(), any()) }
    }

    @Test
    fun `list shows the admin list`() = runTest {
        asStaffInvoking("list", emptyMap())
        coEvery { catalog.adminList() } returns listOf(product())

        ProductCommand(service, catalog).execute(event)

        assertEquals("`my-plugin` My Plugin", sent.captured)
    }

    @Test
    fun `the guard names why each role is refused`() {
        val guard = RoleGuard(protectedRoleIds = setOf(CUSTOMER_ID))
        val cases = listOf(
            Triple(role(public = true), invoker(), "everyone"),
            Triple(role(managed = true), invoker(), "managed by an integration"),
            Triple(role(id = CUSTOMER_ID), invoker(), "reserved by the bot"),
            Triple(role(canInteract = false), invoker(), "cannot manage that role"),
            Triple(role(), invoker(manageRoles = false), "Manage Roles"),
            Triple(role(), invoker(outranks = false), "not below your highest role"),
            Triple(role(), invoker(), null),
            Triple(role(permissions = setOf(Permission.MESSAGE_SEND, Permission.VIEW_CHANNEL)), invoker(), null),
        ) + DANGEROUS_PERMISSIONS.map { Triple(role(permissions = setOf(Permission.VIEW_CHANNEL, it)), invoker(), "administrator, management or moderation") }
        for ((candidate, who, expected) in cases) {
            val problem = guard.problem(candidate, self, who)
            if (expected == null) assertNull(problem) else assertTrue(problem?.contains(expected) == true, "$expected vs $problem")
        }
    }

    @Test
    fun `a role tied by a member without Manage Roles stops the add before the service`() = runTest {
        asStaffInvoking(
            "add",
            mapOf("slug" to text("my-plugin"), "name" to text("My Plugin"), "reason" to text("new"), "role" to roleOption(role())),
        )
        every { event.member } returns staff().also { every { it.hasPermission(Permission.MANAGE_ROLES) } returns false }

        ProductCommand(service, catalog).execute(event)

        assertTrue(sent.captured.contains("Manage Roles"))
        coVerify(exactly = 0) { service.create(any(), any(), any()) }
    }

    @Test
    fun `a long list is cut within the message limit and counts what is left out`() {
        val products = (1..60).map { product("plugin-$it").copy(name = "N".repeat(90)) }

        val text = ProductListFormatter.format(products)

        assertTrue(text.length <= ProductListFormatter.MAX_LENGTH)
        assertTrue(Regex("\\d+ more products not shown").containsMatchIn(text))
    }

    private companion object {
        const val STAFF_ID = 42L
        const val ROLE_ID = 1000L
        const val CUSTOMER_ID = 2000L
        val DANGEROUS_PERMISSIONS = listOf(
            Permission.ADMINISTRATOR, Permission.MANAGE_SERVER, Permission.MANAGE_ROLES, Permission.MANAGE_CHANNEL,
            Permission.MANAGE_PERMISSIONS, Permission.MANAGE_WEBHOOKS, Permission.MANAGE_THREADS, Permission.MESSAGE_MANAGE,
            Permission.NICKNAME_MANAGE, Permission.KICK_MEMBERS, Permission.BAN_MEMBERS, Permission.MODERATE_MEMBERS,
            Permission.MESSAGE_MENTION_EVERYONE,
        )
    }
}
