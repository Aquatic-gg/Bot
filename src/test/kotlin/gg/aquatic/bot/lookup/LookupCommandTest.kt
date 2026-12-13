package gg.aquatic.bot.lookup

import gg.aquatic.bot.audit.Actor
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.entities.Role
import net.dv8tion.jda.api.entities.User
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.InteractionHook
import net.dv8tion.jda.api.interactions.commands.DefaultMemberPermissions
import net.dv8tion.jda.api.interactions.commands.OptionMapping
import net.dv8tion.jda.api.requests.restaction.WebhookMessageCreateAction
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals

class LookupCommandTest {
    private val lookup = mockk<UserLookup>()
    private val event = mockk<SlashCommandInteractionEvent>()
    private val reply = mockk<ReplyCallbackAction>()
    private val hook = mockk<InteractionHook>()
    private val action = mockk<WebhookMessageCreateAction<Message>>()
    private val command = LookupCommand(lookup)

    private fun asStaffInvoking() {
        val role = mockk<Role> { every { idLong } returns ROLE_ID }
        every { event.member } returns mockk<Member> {
            every { hasPermission(Permission.MANAGE_SERVER) } returns true
            every { idLong } returns STAFF_ID
            every { roles } returns listOf(role)
        }
        every { event.deferReply(true) } returns reply
        every { reply.submit() } returns CompletableFuture.completedFuture(hook)
        every { event.getOption("user") } returns mockk<OptionMapping> {
            every { asUser } returns mockk<User> { every { idLong } returns TARGET_ID }
        }
        every { event.hook } returns hook
        every { hook.sendMessageEmbeds(any<MessageEmbed>(), *anyVararg()) } returns action
        every { action.setAllowedMentions(any()) } returns action
        every { action.submit() } returns CompletableFuture.completedFuture<Message>(null)
        coEvery { lookup.profile(any(), any(), any(), any()) } returns UserProfile(TARGET_ID, emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
    }

    @Test
    fun `a member without Manage Server is refused privately and the lookup is never asked`() = runTest {
        every { event.member } returns mockk<Member> { every { hasPermission(Permission.MANAGE_SERVER) } returns false }
        every { event.reply(any<String>()) } returns reply
        every { reply.setEphemeral(true) } returns reply
        every { reply.submit() } returns CompletableFuture.completedFuture(hook)

        command.execute(event)

        verify(exactly = 1) { reply.setEphemeral(true) }
        verify(exactly = 0) { event.deferReply(any<Boolean>()) }
        coVerify(exactly = 0) { lookup.profile(any(), any(), any(), any()) }
    }

    @Test
    fun `staff get a deferred private answer from the lookup service with their id, roles and the command path`() = runTest {
        asStaffInvoking()

        command.execute(event)

        verifyOrder {
            event.deferReply(true)
            hook.sendMessageEmbeds(any<MessageEmbed>(), *anyVararg())
        }
        coVerify(exactly = 1) { lookup.profile(Actor.Staff(STAFF_ID), setOf(ROLE_ID), TARGET_ID, "/lookup user") }
    }

    @Test
    fun `the answer allows no mentions`() = runTest {
        asStaffInvoking()
        val allowed = slot<Collection<Message.MentionType>>()
        every { action.setAllowedMentions(capture(allowed)) } returns action

        command.execute(event)

        assertEquals(emptySet(), allowed.captured.toSet())
    }

    @Test
    fun `the command is guild-only and hidden behind Manage Server`() {
        assertEquals(setOf(InteractionContextType.GUILD), command.data.contexts)
        assertEquals(DefaultMemberPermissions.enabledFor(Permission.MANAGE_SERVER), command.data.defaultPermissions)
    }

    private companion object {
        const val STAFF_ID = 100L
        const val ROLE_ID = 200L
        const val TARGET_ID = 300L
    }
}
