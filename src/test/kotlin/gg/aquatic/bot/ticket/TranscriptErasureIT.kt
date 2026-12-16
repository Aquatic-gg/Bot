package gg.aquatic.bot.ticket

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditLog
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.privacy.ErasureResult
import gg.aquatic.bot.privacy.ErasureService
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.testkit.OperationBarrier
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.Tag
import java.time.Duration
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Tag("integration")
class TranscriptErasureIT {
    private val fixtures = TicketFixtures()
    private val clock = fixtures.clock
    private val database = fixtures.database
    private val store = fixtures.store()
    private val product = fixtures.product()
    private val discord = FakeTicketDiscord()
    private val erasure = ErasureService(database, clock)
    private val transcripts = erasure.transcripts
    private val service = TicketService(
        store, fixtures.audited, discord, TicketGate.AllowAll, ProductCatalog(database),
        TranscriptWriter(transcripts, discord), 100L, erasure.operations,
    )
    private val history = ThreadHistory(
        listOf(
            TranscriptLine(clock.instant(), "Sam", "first", listOf("private attachment"), 7L),
            TranscriptLine(clock.instant(), "Sam", "second", authorId = 8L),
        ),
        truncated = false,
    )

    private suspend fun open(): Ticket {
        service.open(9L, RawTicketForm(product.toString(), "1.21.4", "Paper", "4.2.0", "https://mclo.gs/aBc1234"))
        return assertNotNull(store.byThread(9_000_000_000L))
    }

    private suspend fun close(ticket: Ticket) {
        discord.history = history
        service.close(111L, isStaff = true, ticketId = ticket.id)
    }

    private suspend fun erase(user: Long) = erasure.confirm(erasure.request(user), 111L, true)

    @Test
    fun `staff download of a settled ticket protects its opener and authors until the file is sent`() = runBlocking {
        val ticket = open()
        close(ticket)
        clock.advance(Duration.ofDays(31))
        val retention = TicketTranscriptRetentionJob(transcripts, 30, clock)
        assertNotNull(transcripts.reserve(ticket.id)).use {
            val sent = assertNotNull(transcripts.body(ticket.id))
            assertEquals(ErasureResult.BLOCKED, erase(9L))
            assertEquals(ErasureResult.BLOCKED, erase(7L))
            assertEquals(ErasureResult.ERASED, erase(10L))
            assertFalse(transcripts.removeReviewed(ticket.id, 111L))
            retention.run()
            assertEquals(sent, transcripts.body(ticket.id))
        }
        assertEquals(ErasureResult.ERASED, erase(7L))
        assertFalse("first" in assertNotNull(transcripts.body(ticket.id)))
        assertTrue(transcripts.removeReviewed(ticket.id, 111L))
        assertEquals(ErasureResult.ERASED, erase(9L))
    }

    @Test
    fun `a ticket waiting on admission protects only its opener until cancellation`() = runBlocking {
        val gate = OperationBarrier()
        val opening = TicketService(
            store, fixtures.audited, discord, TicketGate { gate.pause(); TicketGate.Decision.Allowed },
            ProductCatalog(database), TranscriptWriter(transcripts, discord), 100L, erasure.operations,
        )
        val form = RawTicketForm(product.toString(), "1.21.4", "Paper", "4.2.0", null)
        val work = async { opening.open(9L, form) }
        gate.awaitEntry()
        assertEquals(ErasureResult.BLOCKED, erase(9L))
        assertEquals(ErasureResult.ERASED, erase(10L))
        work.cancelAndJoin()
        assertEquals(ErasureResult.ERASED, erase(9L))
        assertTrue(discord.created.isEmpty())
    }

    @Test
    fun `retention cannot unblock an erasure while Discord is archiving the transcript`() = runBlocking {
        val ticket = open()
        val archive = OperationBarrier()
        discord.beforeArchive = archive::pause
        val writer = async { close(ticket) }
        archive.awaitEntry()
        clock.advance(Duration.ofDays(31))
        val retention = TicketTranscriptRetentionJob(transcripts, 30, clock)
        retention.run()
        assertNotNull(transcripts.body(ticket.id))
        assertEquals(ErasureResult.BLOCKED, erase(9L))
        assertEquals(ErasureResult.BLOCKED, erase(7L))
        archive.release()
        writer.await()
        assertEquals(1, discord.dms.size)
        retention.run()
        assertNull(transcripts.body(ticket.id))
        assertEquals(ErasureResult.ERASED, erase(9L))
        TranscriptWriter(transcripts, discord).finish(ticket)
        assertEquals(1, discord.dms.size)
    }

    @Test
    fun `cancelling an active delivery allows the next purge to expire it`() = runBlocking {
        val ticket = open()
        val archive = OperationBarrier()
        discord.beforeArchive = archive::pause
        val writer = async { close(ticket) }
        archive.awaitEntry()
        writer.cancelAndJoin()
        clock.advance(Duration.ofDays(31))
        TicketTranscriptRetentionJob(transcripts, 30, clock).run()
        assertNull(transcripts.body(ticket.id))
        assertEquals(ErasureResult.ERASED, erase(7L))
        assertTrue(discord.dms.isEmpty())
    }

    @Test
    fun `erasure removes only the author's parts even with duplicate names`() = runBlocking {
        val ticket = open()
        close(ticket)
        assertContains(assertNotNull(transcripts.body(ticket.id)), "private attachment")
        assertEquals(ErasureResult.ERASED, erase(7L))
        assertEquals("[2026-01-01 00:00:00 UTC] Sam: second\n", transcripts.body(ticket.id))
    }

    @Test
    fun `an older open thread does not reimport erased contributions on close`() = runBlocking {
        val ticket = open()
        clock.advance(Duration.ofMinutes(1))
        assertEquals(ErasureResult.ERASED, erase(7L))
        close(ticket)
        val copy = assertNotNull(discord.dms.single().message.fileBytes).decodeToString()
        assertEquals("[2026-01-01 00:00:00 UTC] Sam: second\n", copy)
        assertEquals(copy, transcripts.body(ticket.id))
    }

    @Test
    fun `opener erasure prevents an old writer from restoring the transcript`() = runBlocking {
        val ticket = open()
        assertEquals(ErasureResult.BLOCKED, erase(9L))
        close(ticket)
        assertEquals(ErasureResult.ERASED, erase(9L))
        assertNull(transcripts.save(ticket, history))
        assertNull(transcripts.body(ticket.id))
        assertEquals(0L, database.transaction { TranscriptPartTable.selectAll().count() })
        val erased = assertNotNull(store.find(ticket.id))
        assertNull(erased.threadId)
        assertNull(erased.logLink)
        assertNull(erased.openerDiscordId)
    }

    @Test
    fun `pending delivery defers another author's erasure until it settles`() = runBlocking {
        val ticket = open()
        close(ticket)
        database.transaction {
            TicketTable.update({ TicketTable.id eq ticket.id }) { it[transcriptState] = "PENDING" }
        }
        assertEquals(ErasureResult.BLOCKED, erase(7L))
        assertFalse(transcripts.removeReviewed(ticket.id, 111L))
        transcripts.settle(ticket.id, TranscriptState.DELIVERED)
        assertEquals(ErasureResult.ERASED, erase(7L))
    }

    @Test
    fun `a reviewed whole transcript removal is recorded once`() = runBlocking {
        val ticket = open()
        close(ticket)
        database.transaction {
            TranscriptPartTable.deleteWhere { ticketId eq ticket.id }
            TicketTranscriptTable.update({ TicketTranscriptTable.ticketId eq ticket.id }) {
                it[body] = "[2026-01-01 00:00:00 UTC] Sam: legacy message\n"
            }
        }
        assertEquals(ErasureResult.ERASED, erase(7L))
        assertContains(assertNotNull(transcripts.body(ticket.id)), "Sam: legacy message")
        assertTrue(transcripts.removeReviewed(ticket.id, 111L))
        assertFalse(transcripts.removeReviewed(ticket.id, 111L))
        assertNull(transcripts.body(ticket.id))
        val audit = AuditLog(database).history(AuditTarget(AuditTargetKind.USER, ticket.openerSubject))
        assertEquals(1, audit.count { it.action.value == "ticket.erase_transcript" })
    }

    @Test
    fun `retention settles a failed delivery before removing its stored body`() = runBlocking {
        val ticket = open()
        close(ticket)
        database.transaction {
            TicketTable.update({ TicketTable.id eq ticket.id }) { it[transcriptState] = "PENDING" }
            TicketTranscriptTable.update({ TicketTranscriptTable.ticketId eq ticket.id }) {
                it[createdAt] = clock.instant().minus(Duration.ofDays(31)).atOffset(ZoneOffset.UTC)
            }
        }
        TicketTranscriptRetentionJob(transcripts, 30, clock).run()
        TranscriptWriter(transcripts, discord).finish(ticket)
        assertNull(transcripts.body(ticket.id))
        assertEquals(1, discord.dms.size)
        assertEquals(ErasureResult.ERASED, erase(9L))
    }

    @Test
    fun `retention ends pending imports even if no transcript was saved`() = runBlocking {
        val ticket = open()
        fixtures.audited.write(Actor.Staff(111L), fixtures.reason) { store.close(it, ticket.id, 111L, CloseKind.STAFF) }
        val retention = TicketTranscriptRetentionJob(transcripts, 30, clock)
        clock.advance(Duration.ofDays(30))
        retention.run()
        assertEquals(TranscriptState.PENDING, transcripts.state(ticket.id))
        clock.advance(Duration.ofSeconds(1))
        retention.run()
        TranscriptWriter(transcripts, discord).finish(ticket)
        assertNull(transcripts.save(ticket, history))
        assertNull(transcripts.body(ticket.id))
        assertTrue(discord.dms.isEmpty())
        assertEquals(ErasureResult.ERASED, erase(9L))
    }

    @Test
    fun `retention purges indexed messages and their author keys`() = runBlocking {
        val ticket = open()
        close(ticket)
        assertEquals(2L, database.transaction { TranscriptPartTable.selectAll().count() })
        database.transaction {
            TicketTranscriptTable.update({ TicketTranscriptTable.ticketId eq ticket.id }) {
                it[createdAt] = clock.instant().minus(Duration.ofDays(31)).atOffset(ZoneOffset.UTC)
            }
        }
        TicketTranscriptRetentionJob(transcripts, 30, clock).run()
        assertEquals(0L, database.transaction { TranscriptPartTable.selectAll().count() })
    }
}
