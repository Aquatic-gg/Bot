package gg.aquatic.bot.audit

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.InteractionHook
import net.dv8tion.jda.api.interactions.commands.OptionMapping
import net.dv8tion.jda.api.requests.restaction.WebhookMessageCreateAction
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction
import java.util.concurrent.CompletableFuture
import kotlin.test.Test

class AuditCommandTest {
    private val log = mockk<AuditLog>()
    private val event = mockk<SlashCommandInteractionEvent>()
    private val reply = mockk<ReplyCallbackAction>()
    private val hook = mockk<InteractionHook>()

    private fun member(staff: Boolean): Member = mockk<Member>().also {
        every { it.hasPermission(Permission.MANAGE_SERVER) } returns staff
    }

    @Test
    fun `a member without Manage Server is refused privately and nothing is read or deferred`() = runTest {
        every { event.member } returns member(staff = false)
        every { event.reply(any<String>()) } returns reply
        every { reply.setEphemeral(true) } returns reply
        every { reply.submit() } returns CompletableFuture.completedFuture(hook)

        AuditCommand(log).execute(event)

        verify(exactly = 1) { reply.setEphemeral(true) }
        verify(exactly = 0) { event.deferReply(any<Boolean>()) }
        coVerify(exactly = 0) { log.page(any(), any()) }
    }

    @Test
    fun `staff get the page of the product formatted through the hook after the interaction is deferred`() = runTest {
        every { event.member } returns member(staff = true)
        every { event.deferReply(true) } returns reply
        every { reply.submit() } returns CompletableFuture.completedFuture(hook)
        every { event.subcommandName } returns "product"
        every { event.getOption("id") } returns mockk<OptionMapping> { every { asLong } returns 7L }
        every { event.hook } returns hook
        coEvery { log.page(AuditTarget(AuditTargetKind.PRODUCT, 7L), any()) } returns AuditPage(emptyList(), 0)
        val sent = mockk<WebhookMessageCreateAction<Message>>()
        every { sent.submit() } returns CompletableFuture.completedFuture<Message>(null)
        every { hook.sendMessage("No audit entries.") } returns sent

        AuditCommand(log).execute(event)

        verify(exactly = 1) { hook.sendMessage("No audit entries.") }
    }
}
