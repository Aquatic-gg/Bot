package gg.aquatic.bot.ticket

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditLog
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.privacy.MemberOperations
import gg.aquatic.bot.product.ProductCatalog
import io.mockk.coEvery
import io.mockk.spyk
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.Tag
import java.time.Duration
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Tag("integration")
class TicketLifecycleIT {
    private val fixtures = TicketFixtures()
    private val clock = fixtures.clock
    private val store = fixtures.store()
    private val product = fixtures.product()
    private val discord = FakeTicketDiscord()
    private val transcripts = TranscriptStore(fixtures.database)
    private val service = TicketService(
        store, fixtures.audited, discord, TicketGate.AllowAll, ProductCatalog(fixtures.database),
        TranscriptWriter(transcripts, discord), SUPPORT_ROLE, MemberOperations(),
    )
    private val job = TicketLifecycleJob(store, service, warnHours = 48, closeHours = 24)
    private val log = AuditLog(fixtures.database)
    private val opener = 700L

    private fun open(user: Long = opener): Ticket {
        runBlocking { service.open(user, RawTicketForm(product.toString(), "1.21.4", "Paper", "4.2.0", null)) }
        return assertNotNull(runBlocking { store.byThread(8_999_999_999L + discord.created.size) })
    }

    private fun fresh(ticket: Ticket) = assertNotNull(runBlocking { store.find(ticket.id) })

    private fun run() = runBlocking { job.run() }

    private fun pass(hours: Long = 0, minutes: Long = 0) = clock.advance(Duration.ofHours(hours).plusMinutes(minutes))

    private fun warnings() = discord.posts.filter { it.text.contains("no reply") }

    @Test
    fun `a ticket idle for 47 hours is not warned and at 48 hours it is warned once`() {
        val ticket = open()

        pass(hours = 47)
        run()
        assertTrue(warnings().isEmpty())

        pass(hours = 1)
        run()
        run()

        val warning = warnings().single()
        assertEquals(ticket.threadId, warning.threadId)
        assertEquals(opener, warning.pingUserId)
        assertTrue(warning.text.startsWith("<@$opener> "), "the opener is mentioned in the text, not only allowed to be: ${warning.text}")
        assertEquals(clock.instant(), fresh(ticket).warnedAt)
    }

    @Test
    fun `a reply between choosing the ticket and warning it stops the warning`() {
        val ticket = open()
        pass(hours = 48)
        val chosen = runBlocking { store.dueForWarning(48) }.single()
        assertTrue(runBlocking { service.onMessage(assertNotNull(ticket.threadId), authorIsStaff = false) })

        runBlocking { service.warnIdle(chosen, 24) }

        assertTrue(warnings().isEmpty())
        assertNull(fresh(ticket).warnedAt)
    }

    @Test
    fun `a warning cancelled while it is posted clears the warned mark`() {
        val ticket = open()
        pass(hours = 48)
        val chosen = runBlocking { store.dueForWarning(48) }.single()
        discord.onPost = {
            currentCoroutineContext().job.cancel()
            awaitCancellation()
        }

        runBlocking { launch { service.warnIdle(chosen, 24) }.join() }

        assertNull(fresh(ticket).warnedAt)
    }

    @Test
    fun `a failing unwarn does not hide why the warning could not be posted`() {
        open()
        pass(hours = 48)
        val chosen = runBlocking { store.dueForWarning(48) }.single()
        val postFailure = IllegalStateException("discord is down")
        val unwarnFailure = IllegalStateException("database is down")
        val spy = spyk(store)
        coEvery { spy.unwarn(any(), any()) } throws unwarnFailure
        discord.onPost = { throw postFailure }
        val failing = TicketService(
            spy, fixtures.audited, discord, TicketGate.AllowAll, ProductCatalog(fixtures.database),
            TranscriptWriter(transcripts, discord), SUPPORT_ROLE, MemberOperations(),
        )

        val thrown = assertFailsWith<IllegalStateException> { runBlocking { failing.warnIdle(chosen, 24) } }

        assertEquals("discord is down", thrown.message)
        val chain = generateSequence<Throwable>(thrown) { it.cause }.toList()
        assertTrue(chain.any { link -> link.suppressed.any { it.message == "database is down" } }, "chain: $chain")
    }

    @Test
    fun `a staff close between choosing the ticket and warning it posts nothing in the closed thread`() {
        val ticket = open()
        pass(hours = 48)
        val chosen = runBlocking { store.dueForWarning(48) }.single()
        runBlocking { service.close(111L, true, ticket.id) }

        runBlocking { service.warnIdle(chosen, 24) }

        assertTrue(warnings().isEmpty())
        assertNull(fresh(ticket).warnedAt)
    }

    @Test
    fun `a reply between choosing the ticket and closing it keeps it open`() {
        val ticket = open()
        pass(hours = 48)
        run()
        pass(hours = 24)
        val chosen = runBlocking { store.dueForClose(24) }.single()
        assertTrue(runBlocking { service.onMessage(assertNotNull(ticket.threadId), authorIsStaff = false) })

        runBlocking { service.closeIdle(chosen, 24) }

        assertEquals(TicketStatus.OPEN, fresh(ticket).status)
        assertTrue(discord.archived.isEmpty())
    }

    @Test
    fun `a warned ticket stays open until the close hours have passed and then closes with a system entry`() {
        val ticket = open()
        pass(hours = 48)
        run()

        pass(hours = 23, minutes = 59)
        run()
        assertEquals(TicketStatus.OPEN, fresh(ticket).status)

        pass(minutes = 1)
        run()

        val closed = fresh(ticket)
        assertEquals(TicketStatus.CLOSED, closed.status)
        assertEquals(CloseKind.INACTIVITY, closed.closeKind)
        assertNull(closed.closedBySubject)
        assertEquals(TranscriptState.DELIVERED, closed.transcriptState)
        val entry = runBlocking { log.history(AuditTarget(AuditTargetKind.USER, ticket.openerSubject)) }.single()
        assertEquals(Actor.System("ticket-inactivity"), entry.actor)
        assertEquals("ticket.close", entry.action.value)
        assertEquals(1, discord.dms.size)
        assertEquals(listOf(ticket.threadId), discord.archived)
    }

    @Test
    fun `a message after the warning clears it and the ticket is not closed on the old warning`() {
        val ticket = open()
        pass(hours = 48)
        run()
        pass(hours = 20)
        assertTrue(runBlocking { service.onMessage(assertNotNull(ticket.threadId), authorIsStaff = false) })
        assertNull(fresh(ticket).warnedAt)

        pass(hours = 10)
        run()

        assertEquals(TicketStatus.OPEN, fresh(ticket).status)
        assertEquals(1, warnings().size)
    }

    @Test
    fun `the inactive license marker neither closes a ticket early nor spares it`() {
        val ticket = open()
        runBlocking { fixtures.database.transaction { TicketTable.update({ TicketTable.id eq ticket.id }) { it[licenseInactive] = true } } }

        pass(hours = 10)
        run()
        assertEquals(TicketStatus.OPEN, fresh(ticket).status)
        assertTrue(warnings().isEmpty())

        pass(hours = 38)
        run()
        assertEquals(1, warnings().size)
        pass(hours = 24)
        run()
        assertEquals(CloseKind.INACTIVITY, fresh(ticket).closeKind)
    }

    @Test
    fun `a close whose transcript died is finished by the job after the grace and only once`() {
        val ticket = open()
        runBlocking { fixtures.audited.write(Actor.Staff(111L), fixtures.reason) { store.close(it, ticket.id, 111L, CloseKind.STAFF) } }
        assertEquals(TranscriptState.PENDING, fresh(ticket).transcriptState)

        pass(minutes = 1)
        run()
        assertEquals(TranscriptState.PENDING, fresh(ticket).transcriptState)
        assertTrue(discord.dms.isEmpty())

        pass(minutes = 2)
        run()
        run()

        assertEquals(TranscriptState.DELIVERED, fresh(ticket).transcriptState)
        assertEquals(1, discord.dms.size)
        assertEquals(opener, discord.dms.single().userId)
    }

    @Test
    fun `a ticket whose thread was deleted is closed as gone with an empty transcript`() {
        val ticket = open()
        discord.existing.remove(assertNotNull(ticket.threadId))

        pass(hours = 48)
        run()

        val closed = fresh(ticket)
        assertEquals(CloseKind.THREAD_GONE, closed.closeKind)
        assertTrue(warnings().isEmpty())
        assertNotNull(runBlocking { transcripts.body(ticket.id) })
        assertNotNull(closed.closedAt)
        assertTrue(closed.transcriptState != TranscriptState.PENDING)
    }

    @Test
    fun `a pending ticket that never got a thread is dropped after ten minutes`() {
        val pending = assertIs<OpenResult.Opened>(runBlocking { store.open(fixtures.newTicket(opener, product)) }).ticket

        pass(minutes = 9)
        run()
        assertNotNull(runBlocking { store.find(pending.id) })

        pass(minutes = 2)
        run()
        assertNull(runBlocking { store.find(pending.id) })
    }

    private fun legacyTranscript(ticket: Ticket, text: String) {
        TicketTranscriptTable.insert {
            it[ticketId] = ticket.id
            it[subjectId] = ticket.openerSubject
            it[body] = text
            it[truncated] = false
        }
    }

    @Test
    fun `retention deletes transcripts older than the horizon and keeps the newer ones`() {
        val old = open()
        val recent = open(user = 701L)
        runBlocking {
            fixtures.database.transaction {
                legacyTranscript(old, "old")
                legacyTranscript(recent, "recent")
                TicketTranscriptTable.update({ TicketTranscriptTable.ticketId eq old.id }) {
                    it[createdAt] = clock.instant().minus(Duration.ofDays(31)).atOffset(ZoneOffset.UTC)
                }
            }
        }

        runBlocking { TicketTranscriptRetentionJob(transcripts, 30, clock).run() }

        assertNull(runBlocking { transcripts.body(old.id) })
        assertEquals("recent", runBlocking { transcripts.body(recent.id) })
        assertEquals(1L, runBlocking { fixtures.database.transaction { TicketTranscriptTable.selectAll().count() } })
    }

    private companion object {
        const val SUPPORT_ROLE = 555L
    }
}
