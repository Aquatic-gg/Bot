package gg.aquatic.bot.privacy

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.InteractionHook
import net.dv8tion.jda.api.requests.restaction.WebhookMessageCreateAction
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction
import java.io.IOException
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class ForgetCommandTest {
    private val event = mockk<SlashCommandInteractionEvent>()
    private val sent = slot<String>()
    private val requests = mutableListOf<Long>()
    private val confirmations = mutableListOf<Pair<Long, Long>>()
    private val removed = mutableListOf<Long>()
    private var allowed = true
    private val staff = ForgetConfirmCommand(
        guildId = 99L,
        subjectOf = { 7L },
        confirm = { id, actor, _ ->
            confirmations.add(id to actor)
            ErasureResult.ERASED
        },
        removeTranscript = { id, _ -> removed.add(id) },
    )

    init {
        val reply = mockk<ReplyCallbackAction>()
        val hook = mockk<InteractionHook>()
        val action = mockk<WebhookMessageCreateAction<Message>>()
        every { event.guild } returns mockk { every { idLong } returns 99L }
        every { event.member } returns mockk { every { hasPermission(Permission.MANAGE_SERVER) } answers { allowed } }
        every { event.user } returns mockk { every { idLong } returns 5L }
        every { event.deferReply(true) } returns reply
        every { reply.submit() } returns CompletableFuture.completedFuture(hook)
        every { event.hook } returns hook
        every { hook.sendMessage(capture(sent)) } returns action
        every { action.setEphemeral(true) } returns action
        every { action.setAllowedMentions(emptyList()) } returns action
        every { action.submit() } returns CompletableFuture.completedFuture<Message>(null)
        every { event.subcommandName } returns "request"
        every { event.getOption("id") } returns mockk { every { asLong } returns 12L }
        every { event.getOption("reviewed") } returns mockk { every { asBoolean } returns true }
        every { event.getOption("member") } returns mockk { every { asUser } returns mockk { every { idLong } returns 7L } }
    }

    @Test
    fun `a private request is bound to the invoking member`() = runTest {
        ForgetMeCommand(99L) { requests.add(it); 17L }.execute(event)
        assertEquals(listOf(5L), requests)
        assertContains(sent.captured, "#17")
        assertContains(sent.captured, "cannot be claimed again")
    }

    @Test
    fun `a command outside the configured guild never creates a request`() = runTest {
        every { event.guild } returns null
        ForgetMeCommand(99L) { requests.add(it); 17L }.execute(event)
        assertEquals(emptyList(), requests)
        assertContains(sent.captured, "community server")
    }

    @Test
    fun `a failure in the database reveals no exception text`() = runTest {
        ForgetMeCommand(99L) { throw IOException("private details") }.execute(event)
        assertFalse("private details" in sent.captured)
        assertContains(sent.captured, "could not be confirmed")
    }

    @Test
    fun `staff confirmation binds the request and actual staff actor`() = runTest {
        staff.execute(event)
        assertEquals(listOf(12L to 5L), confirmations)
        assertContains(sent.captured, "#12 completed")
    }

    @Test
    fun `a different target cannot be substituted for the requester`() = runTest {
        every { event.getOption("member") } returns mockk { every { asUser } returns mockk { every { idLong } returns 6L } }
        staff.execute(event)
        assertEquals(emptyList(), confirmations)
        assertContains(sent.captured, "matches the member")
    }

    @Test
    fun `losing Manage Server during lookup aborts the operation`() = runTest {
        every { event.member?.hasPermission(Permission.MANAGE_SERVER) } returnsMany listOf(true, false)
        staff.execute(event)
        assertEquals(emptyList(), confirmations)
        assertContains(sent.captured, "Manage Server")
    }

    @Test
    fun `manual transcript removal refuses nonstaff`() = runTest {
        every { event.subcommandName } returns "transcript"
        allowed = false
        staff.execute(event)
        assertEquals(emptyList(), removed)
        assertContains(sent.captured, "Manage Server")
    }

    @Test
    fun `manual transcript removal requires explicit confirmation`() = runTest {
        every { event.subcommandName } returns "transcript"
        every { event.getOption("reviewed") } returns mockk { every { asBoolean } returns false }
        staff.execute(event)
        assertEquals(emptyList(), removed)
        assertContains(sent.captured, "manual review")
    }
}
