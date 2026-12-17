package gg.aquatic.bot.ticket

import gg.aquatic.bot.analysis.AnalysisInput
import gg.aquatic.bot.audit.AuditLog
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.privacy.MemberOperations
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.stats.InMemoryStatsStore
import gg.aquatic.bot.stats.MarketStats
import gg.aquatic.bot.stats.ProductStats
import gg.aquatic.bot.stats.StatsStore
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.Tag
import java.io.IOException
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Tag("integration")
class TicketServiceIT {
    private val fixtures = TicketFixtures()
    private val store = fixtures.store()
    private val product = fixtures.product()
    private val discord = FakeTicketDiscord()
    private val transcriptStore = TranscriptStore(fixtures.database)
    private val writer = TranscriptWriter(transcriptStore, discord)
    private val log = AuditLog(fixtures.database)
    private val opener = 700L
    private val staff = 111L

    private fun service(versions: VersionLookup? = null, gate: TicketGate = TicketGate.AllowAll) =
        TicketService(store, fixtures.audited, discord, gate, ProductCatalog(fixtures.database), writer, SUPPORT_ROLE, MemberOperations(), versions)

    private fun lookup(stats: StatsStore) = VersionLookup(stats)

    private fun form() = RawTicketForm(product.toString(), "1.21.4", "Paper", "4.2.0", null)

    private fun open(service: TicketService = service(), user: Long = opener): Ticket {
        runBlocking { service.open(user, form()) }
        val threadId = discord.created.size.let { 9_000_000_000L + it - 1 }
        return assertNotNull(runBlocking { store.byThread(threadId) })
    }

    private fun rows() = runBlocking { fixtures.database.transaction { TicketTable.selectAll().count() } }

    private fun entries(ticket: Ticket) = runBlocking { log.history(AuditTarget(AuditTargetKind.USER, ticket.openerSubject)) }

    private fun fresh(ticket: Ticket) = assertNotNull(runBlocking { store.find(ticket.id) })

    @Test
    fun `a YAML check uses the open ticket product and declared plugin version`() {
        val ticket = open()
        val replies = TicketAnalysis(store, discord) { slug, version, path, _ -> "$slug/$version/$path" }
        val input = AnalysisInput("settings.yml", listOf("enabled: true"), false)
        val result = runBlocking { replies.validate(assertNotNull(ticket.threadId), input) }
        assertEquals("crates/4.2.0/settings.yml", result)
    }

    @Test
    fun `a result arriving after the staff closed the ticket is discarded`() {
        val service = service()
        val ticket = open(service)
        val replies = TicketAnalysis(store, discord) { _, _, _, _ -> error("closed ticket") }
        val thread = assertNotNull(ticket.threadId)
        runBlocking { service.close(staff, isStaff = true, ticketId = ticket.id) }
        assertEquals(TicketStatus.CLOSED, fresh(ticket).status)
        val before = discord.posts.toList()
        runBlocking { replies.post(thread, "Late YAML result") }
        assertEquals(before, discord.posts)
        assertNull(runBlocking { store.configTarget(thread) })
    }

    @Test
    fun `a gate denial prevents a thread when the channel is unavailable`() {
        val denied = service(gate = { TicketGate.Decision.Denied("You cannot open tickets.") })

        val answer = runBlocking { denied.open(opener, form()) }

        assertEquals("You cannot open tickets.", answer)
        assertEquals(0L, rows())
        assertTrue(discord.created.isEmpty())
    }

    @Test
    fun `a ban imposed after the form opens prevents ticket creation and support notifications`() = runBlocking {
        val service = service()
        val submission = form()
        fixtures.ban(opener, product)

        assertEquals("You cannot open a support ticket for this product.", service.open(opener, submission))
        assertEquals(0L, rows())
        assertTrue(discord.created.isEmpty())
        assertTrue(discord.openings.isEmpty())
        assertTrue(discord.dms.isEmpty())
    }

    @Test
    fun `an unavailable punishment table cannot admit a ticket`() = runBlocking {
        fixtures.database.transaction { exec("ALTER TABLE punishments RENAME TO unavailable_punishments") }
        val failure = assertFailsWith<ExposedSQLException> { service().open(opener, form()) }
        assertEquals("42P01", failure.sqlState)
        assertEquals(0L, rows())
        assertTrue(discord.created.isEmpty())
    }

    @Test
    fun `an opened ticket has a private thread named by its priority and the support role is pinged in it`() {
        val ticket = open()

        assertEquals(TicketStatus.OPEN, ticket.status)
        assertEquals("[P2] #${ticket.id} Crates", discord.created.single().first)
        assertEquals(opener, discord.created.single().second)
        val opening = discord.openings.single().second
        assertEquals(SUPPORT_ROLE, opening.supportRoleId)
        assertEquals(ticket.id, opening.ticketId)
    }

    @Test
    fun `a thread that cannot be created leaves no ticket row`() {
        discord.createFailure = IllegalStateException("no permission")

        val answer = runBlocking { service().open(opener, form()) }

        assertContains(answer, "could not be opened")
        assertEquals(0L, rows())
    }

    @Test
    fun `an opening message that cannot be posted discards the ticket and archives its thread`() {
        discord.openingFailure = IllegalStateException("missing access")

        val answer = runBlocking { service().open(opener, form()) }

        assertContains(answer, "could not be opened")
        assertEquals(0L, rows())
        assertEquals(discord.created.size, discord.archived.size)
        assertEquals(1, discord.archived.size)
    }

    @Test
    fun `an invalid form leaves no ticket row`() {
        val answer = runBlocking { service().open(opener, form().copy(logLink = "http://example.com/log")) }

        assertContains(answer, "https")
        assertEquals(0L, rows())
        assertTrue(discord.created.isEmpty())
    }

    @Test
    fun `a member without the staff right cannot claim or close and leaves no audit entry`() {
        val service = service()
        val ticket = open(service)

        val claim = runBlocking { service.claim(222L, isStaff = false, ticketId = ticket.id) }
        val close = runBlocking { service.close(222L, isStaff = false, ticketId = ticket.id) }

        assertEquals("Only staff can do that.", claim)
        assertEquals("Only staff can do that.", close)
        assertEquals(TicketStatus.OPEN, fresh(ticket).status)
        assertNull(fresh(ticket).claimedBySubject)
        assertTrue(entries(ticket).isEmpty())
        assertTrue(discord.dms.isEmpty())
    }

    @Test
    fun `staff claim a ticket once and the thread is told`() {
        val service = service()
        val ticket = open(service)

        runBlocking { service.claim(staff, isStaff = true, ticketId = ticket.id) }
        val again = runBlocking { service.claim(staff, isStaff = true, ticketId = ticket.id) }

        assertContains(again, "already claimed")
        assertEquals(listOf("ticket.claim"), entries(ticket).map { it.action.value })
        val posted = discord.posts.single()
        assertEquals(ticket.threadId, posted.threadId)
        assertNull(posted.pingUserId)
    }

    @Test
    fun `a staff close leaves the row closed, an audit entry, the stored transcript and the file in the opener's messages`() {
        val service = service()
        val ticket = open(service)
        discord.history = ThreadHistory(listOf(TranscriptLine(Instant.parse("2026-12-13T10:00:00Z"), "Ann", "my crates are broken")), truncated = false)

        runBlocking { service.close(staff, isStaff = true, ticketId = ticket.id) }

        val closed = fresh(ticket)
        assertEquals(TicketStatus.CLOSED, closed.status)
        assertEquals(TranscriptState.DELIVERED, closed.transcriptState)
        val entry = entries(ticket).single()
        assertEquals("ticket.close", entry.action.value)
        assertEquals(ticket.openerSubject, entry.affectedSubject)
        val body = assertNotNull(runBlocking { transcriptStore.body(ticket.id) })
        assertContains(body, "Ann: my crates are broken")
        val dm = discord.dms.single()
        assertEquals(opener, dm.userId)
        assertEquals("ticket-${ticket.id}.txt", dm.message.fileName)
        assertEquals(body, String(assertNotNull(dm.message.fileBytes), Charsets.UTF_8))
        assertEquals(ticket.id, dm.message.ratingTicketId)
        assertEquals(listOf(ticket.threadId), discord.archived)
    }

    @Test
    fun `a transcript the opener cannot receive is stored and marked undeliverable`() {
        val service = service()
        val ticket = open(service)
        discord.dmResult = DmResult.Closed
        discord.history = ThreadHistory(listOf(TranscriptLine(Instant.parse("2026-12-13T10:00:00Z"), "Ann", "hello")), truncated = false)

        runBlocking { service.close(staff, isStaff = true, ticketId = ticket.id) }

        assertEquals(TranscriptState.UNDELIVERABLE, fresh(ticket).transcriptState)
        assertContains(assertNotNull(runBlocking { transcriptStore.body(ticket.id) }), "hello")
        assertEquals(TicketStatus.CLOSED, fresh(ticket).status)
    }

    @Test
    fun `a second close records one entry and sends one transcript`() {
        val service = service()
        val ticket = open(service)

        runBlocking { service.close(staff, isStaff = true, ticketId = ticket.id) }
        val again = runBlocking { service.close(staff, isStaff = true, ticketId = ticket.id) }

        assertContains(again, "already closed")
        assertEquals(listOf("ticket.close"), entries(ticket).map { it.action.value })
        assertEquals(1, discord.dms.size)
    }

    @Test
    fun `a close whose delivery fails stays owed and the next finish completes it once`() {
        val service = service()
        val ticket = open(service)
        discord.dmFailure = IllegalStateException("discord is down")

        val answer = runBlocking { service.close(staff, isStaff = true, ticketId = ticket.id) }

        assertContains(answer, "is closed")
        assertEquals(TranscriptState.PENDING, fresh(ticket).transcriptState)
        assertEquals(listOf(ticket.id), runBlocking { store.pendingTranscripts() }.map { it.id })

        discord.dmFailure = null
        runBlocking { store.pendingTranscripts().forEach { writer.finish(it) } }
        runBlocking { writer.finish(fresh(ticket)) }

        assertEquals(TranscriptState.DELIVERED, fresh(ticket).transcriptState)
        assertEquals(1, discord.dms.size)
    }

    @Test
    fun `only the opener rates a closed ticket and only once`() {
        val service = service()
        val ticket = open(service)
        runBlocking { service.close(staff, isStaff = true, ticketId = ticket.id) }

        assertEquals("That rating is not possible.", runBlocking { service.rate(999L, ticket.id, 5) })
        assertContains(runBlocking { service.rate(opener, ticket.id, 4) }, "Thank you")
        assertContains(runBlocking { service.rate(opener, ticket.id, 1) }, "already rated")
        assertEquals(4, fresh(ticket).rating)
    }

    @Test
    fun `an outdated plugin version is pointed out in the thread without pinging anyone`() {
        val stats = InMemoryStatsStore()
        runBlocking { stats.saveMarket(product, MarketStats(sourceRef = "spiget:1", version = "4.3.1", fetchedAt = Instant.now())) }
        val service = service(versions = lookup(stats))

        val ticket = open(service)

        val hint = discord.posts.single()
        assertEquals("Update the plugin to 4.3.1 and check whether the problem persists.", hint.text)
        assertEquals(ticket.threadId, hint.threadId)
        assertNull(hint.pingUserId)
    }

    @Test
    fun `a stats store that fails leaves the ticket open with no hint`() {
        val broken = object : StatsStore by InMemoryStatsStore() {
            override suspend fun find(productId: Long): ProductStats = throw IOException("connection reset")
        }
        val service = service(versions = lookup(broken))

        val answer = runBlocking { service.open(opener, form()) }

        assertContains(answer, "is open")
        assertEquals(1L, rows())
        assertTrue(discord.posts.isEmpty())
    }

    @Test
    fun `a rating outside 1 to 5 is refused and leaves the ticket unrated`() {
        val service = service()
        val ticket = open(service)
        runBlocking { service.close(staff, isStaff = true, ticketId = ticket.id) }

        assertEquals("That rating is not possible.", runBlocking { service.rate(opener, ticket.id, 6) })
        assertEquals("That rating is not possible.", runBlocking { service.rate(opener, ticket.id, 0) })
        assertNull(fresh(ticket).rating)
    }

    @Test
    fun `a message in the thread counts as activity and only staff set the first reply`() {
        val service = service()
        val ticket = open(service)
        val thread = assertNotNull(ticket.threadId)

        assertTrue(runBlocking { service.onMessage(thread, authorIsStaff = false) })
        assertNull(fresh(ticket).firstStaffReplyAt)
        assertTrue(runBlocking { service.onMessage(thread, authorIsStaff = true) })
        assertNotNull(fresh(ticket).firstStaffReplyAt)
    }

    private companion object {
        const val SUPPORT_ROLE = 555L
    }
}
