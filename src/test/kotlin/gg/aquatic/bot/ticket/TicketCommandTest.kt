package gg.aquatic.bot.ticket

import gg.aquatic.bot.testkit.MutableClock
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.interactions.InteractionHook
import net.dv8tion.jda.api.interactions.commands.OptionMapping
import net.dv8tion.jda.api.requests.restaction.WebhookMessageCreateAction
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction
import net.dv8tion.jda.api.utils.FileUpload
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TicketCommandTest {
    private val service = mockk<TicketService>()
    private val store = mockk<TicketStore>()
    private val transcripts = mockk<TranscriptStore>()
    private val clock = MutableClock()
    private val event = mockk<SlashCommandInteractionEvent>()
    private val reply = mockk<ReplyCallbackAction>()
    private val hook = mockk<InteractionHook>()
    private val action = mockk<WebhookMessageCreateAction<Message>>()
    private val sent = slot<String>()
    private val command = TicketCommand(service, store, transcripts, clock)

    private fun asStaff(subcommand: String, options: Map<String, Long> = emptyMap()) {
        every { event.member } returns mockk<Member> { every { hasPermission(Permission.MANAGE_SERVER) } returns true }
        every { event.deferReply(true) } returns reply
        every { reply.submit() } returns CompletableFuture.completedFuture(hook)
        every { event.subcommandName } returns subcommand
        every { event.getOption(any<String>()) } answers { options[firstArg()]?.let { value -> mockk<OptionMapping> { every { asLong } returns value } } }
        every { event.hook } returns hook
        every { hook.sendMessage(capture(sent)) } returns action
        every { action.setAllowedMentions(emptyList()) } returns action
        every { action.addFiles(*anyVararg<FileUpload>()) } returns action
        every { action.submit() } returns CompletableFuture.completedFuture<Message>(null)
    }

    private fun ticket(id: Long) = Ticket(
        id, 1L, 700L, 1L, 9L, TicketStatus.CLOSED, TicketPriority.NORMAL, false, "1.21", "Paper", "4.2.0", null,
        Instant.EPOCH, Instant.EPOCH, null, null, null, null, Instant.EPOCH, null, CloseKind.STAFF, TranscriptState.DELIVERED, null,
    )

    @Test
    fun `a member without Manage Server is refused privately and no ticket data is read`() = runTest {
        every { event.member } returns mockk<Member> { every { hasPermission(Permission.MANAGE_SERVER) } returns false }
        every { event.reply(any<String>()) } returns reply
        every { reply.setEphemeral(true) } returns reply
        every { reply.submit() } returns CompletableFuture.completedFuture(hook)

        command.execute(event)

        verify(exactly = 1) { reply.setEphemeral(true) }
        verify(exactly = 0) { event.deferReply(any<Boolean>()) }
        coVerify(exactly = 0) { service.panel() }
        coVerify(exactly = 0) { store.stats(any()) }
        coVerify(exactly = 0) { transcripts.body(any()) }
    }

    @Test
    fun `stats default to 30 days back and answer with the worked figures`() = runTest {
        asStaff("stats")
        val since = slot<Instant>()
        coEvery { store.stats(capture(since)) } returns TicketStats(
            opened = 3, closed = 1, medianFirstReply = Duration.ofMinutes(20), p90FirstReply = Duration.ofMinutes(52),
            staff = listOf(StaffTicketCount(111L, 2, 1), StaffTicketCount(null, 0, 3)),
        )

        command.execute(event)

        assertEquals(clock.instant().minus(Duration.ofDays(30)), since.captured)
        assertEquals(
            "**Tickets in the last 30 days**\nOpened: 3, closed: 1\nFirst staff reply: median 20 min, 90th percentile 52 min\n" +
                "Staff, claimed / closed:\n<@111>: 2 / 1\nerased member: 0 / 3",
            sent.captured,
        )
    }

    @Test
    fun `days outside 1 to 365 are refused before the database is asked`() = runTest {
        for (days in listOf(0L, 366L, -5L)) {
            asStaff("stats", mapOf("days" to days))

            command.execute(event)

            assertEquals("Days must be from 1 to 365.", sent.captured)
        }
        coVerify(exactly = 0) { store.stats(any()) }
    }

    @Test
    fun `a stored transcript is sent as a file and a missing one is explained`() = runTest {
        coEvery { transcripts.reserve(any()) } returns AutoCloseable {}
        asStaff("transcript", mapOf("id" to 5L))
        coEvery { store.find(5L) } returns ticket(5L)
        coEvery { transcripts.body(5L) } returns "[10:00] Ann: hi"

        command.execute(event)

        assertEquals("Transcript of ticket #5.", sent.captured)
        verify(exactly = 1) { action.addFiles(*anyVararg<FileUpload>()) }

        asStaff("transcript", mapOf("id" to 6L))
        coEvery { store.find(6L) } returns ticket(6L)
        coEvery { transcripts.body(6L) } returns null

        command.execute(event)

        assertEquals("Ticket #6 has no stored transcript: it is not closed yet, or the retention period has passed.", sent.captured)
        verify(exactly = 1) { action.addFiles(*anyVararg<FileUpload>()) }
    }

    @Test
    fun `an accepted staff attachment stays reserved through cancellation until Discord finishes`() = runTest {
        asStaff("transcript", mapOf("id" to 5L))
        var released = false
        val started = CompletableDeferred<Unit>()
        val sending = CompletableFuture<Message>()
        coEvery { transcripts.reserve(5L) } returns AutoCloseable { released = true }
        coEvery { store.find(5L) } returns ticket(5L)
        coEvery { transcripts.body(5L) } returns "text"
        every { action.submit() } answers {
            started.complete(Unit)
            sending
        }
        val work = async { command.execute(event) }
        started.await()
        assertFalse(released)
        work.cancel()
        assertFalse(released)
        sending.complete(mockk())
        work.join()
        assertTrue(released)
    }

    @Test
    fun `a failed staff attachment releases the reservation`() = runTest {
        asStaff("transcript", mapOf("id" to 5L))
        var released = false
        coEvery { transcripts.reserve(5L) } returns AutoCloseable { released = true }
        coEvery { store.find(5L) } returns ticket(5L)
        coEvery { transcripts.body(5L) } returns "text"
        every { action.submit() } returns CompletableFuture.failedFuture(IllegalStateException("Discord unavailable"))
        val failure = assertFailsWith<IllegalStateException> { command.execute(event) }
        assertEquals("Discord unavailable", failure.message)
        assertTrue(released)
    }

    @Test
    fun `the panel subcommand posts the panel`() = runTest {
        asStaff("panel")
        coEvery { service.panel() } returns Unit

        command.execute(event)

        coVerify(exactly = 1) { service.panel() }
        assertEquals("Posted the ticket panel in the ticket channel.", sent.captured)
    }
}
