package gg.aquatic.bot.ticket

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditLog
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.Subjects
import gg.aquatic.bot.privacy.ErasureResult
import gg.aquatic.bot.privacy.ErasureService
import gg.aquatic.bot.punishment.PunishResult
import gg.aquatic.bot.punishment.PunishmentRequest
import gg.aquatic.bot.punishment.PunishmentType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Tag
import java.sql.Connection
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Tag("integration")
class TicketStoreIT {
    private val fixtures = TicketFixtures()
    private val store = fixtures.store()
    private val product = fixtures.product()
    private val clock = fixtures.clock
    private val log = AuditLog(fixtures.database)
    private val opener = 700L
    private val staff = 111L
    private var threads = 8_000_000_000L

    private fun open(user: Long = opener, with: TicketStore = store): Ticket =
        assertIs<OpenResult.Opened>(runBlocking { with.open(fixtures.newTicket(user, product)) }).ticket

    private fun openLive(user: Long = opener, with: TicketStore = store): Ticket {
        val pending = open(user, with)
        return assertNotNull(runBlocking { with.attachThread(pending.id, threads++) })
    }

    private fun claim(ticket: Ticket, by: Long = staff) = runBlocking {
        fixtures.audited.write(Actor.Staff(by), fixtures.reason) { store.claim(it, ticket.id, by) }
    }

    private fun close(ticket: Ticket, by: Long? = staff, kind: CloseKind = CloseKind.STAFF) = runBlocking {
        val actor = if (by == null) Actor.System("ticket-inactivity") else Actor.Staff(by)
        fixtures.audited.write(actor, fixtures.reason) { store.close(it, ticket.id, by, kind) }
    }

    private fun history(ticket: Ticket) = runBlocking { log.history(AuditTarget(AuditTargetKind.USER, ticket.openerSubject)) }

    @Test
    fun `a ticket opens pending and becomes open once its thread is attached`() {
        val pending = open()

        assertEquals(TicketStatus.PENDING, pending.status)
        assertNull(pending.threadId)
        assertEquals(opener, pending.openerDiscordId)
        assertEquals(clock.instant(), pending.openedAt)

        val live = assertNotNull(runBlocking { store.attachThread(pending.id, 123L) })
        assertEquals(TicketStatus.OPEN, live.status)
        assertEquals(123L, live.threadId)
        assertNull(runBlocking { store.attachThread(pending.id, 124L) }, "a ticket gets its thread once")
    }

    @Test
    fun `a scoped ban affects only the named product and member`() = runBlocking {
        val other = fixtures.product("menus")
        val subuser = opener + 1
        val license = fixtures.access.license(product, opener, null)
        fixtures.access.subuser(license.id, subuser)
        fixtures.ban(opener, product)

        assertEquals(OpenResult.Banned, store.open(fixtures.newTicket(opener, product)))
        val unrelated = assertIs<OpenResult.Opened>(store.open(fixtures.newTicket(opener, other)))
        assertEquals(other, unrelated.ticket.productId)
        val shared = assertIs<OpenResult.Opened>(store.open(fixtures.newTicket(subuser, product)))
        assertEquals(subuser, shared.ticket.openerDiscordId)
        assertEquals(TicketPriority.BUYER, shared.ticket.priority)
    }

    @Test
    fun `a global ban protects every product without reconnecting an erased identity`() = runBlocking {
        val other = fixtures.product("menus")
        fixtures.ban(opener)
        val privacy = ErasureService(fixtures.database, clock)
        assertEquals(ErasureResult.ERASED, privacy.confirm(privacy.request(opener), staff, reviewed = true))

        assertEquals(OpenResult.Banned, store.open(fixtures.newTicket(opener, product)))
        assertEquals(OpenResult.Banned, store.open(fixtures.newTicket(opener, other)))
        assertNull(fixtures.database.transaction { Subjects.existing(this, opener) })
    }

    @Test
    fun `expiry lifts a ban at the deadline before the sweep`() = runBlocking {
        fixtures.ban(opener, duration = Duration.ofHours(1))
        val request = fixtures.newTicket(opener, product)
        clock.advance(Duration.ofMinutes(59))
        assertEquals(OpenResult.Banned, store.open(request))
        clock.advance(Duration.ofMinutes(1))
        assertEquals(clock.instant(), assertIs<OpenResult.Opened>(store.open(request)).ticket.openedAt)
    }

    @Test
    fun `pardoning the ticket ban restores support even when blacklisted`() = runBlocking {
        val blacklist = PunishmentRequest(opener, PunishmentType.BLACKLIST)
        assertIs<PunishResult.Created>(fixtures.punishments.create(fixtures.staff, fixtures.reason, blacklist))
        val ban = fixtures.ban(opener, product)
        val request = fixtures.newTicket(opener, product)
        assertEquals(OpenResult.Banned, store.open(request))

        assertIs<PunishResult.Pardoned>(fixtures.punishments.pardon(fixtures.staff, fixtures.reason, ban))
        assertEquals(opener, assertIs<OpenResult.Opened>(store.open(request)).ticket.openerDiscordId)
    }

    @Test
    fun `a concurrent submission observes the ban committed while it waits`() = runBlocking {
        val (ban, submission) = fixtures.access.openObserver().use { observer ->
            observer.autoCommit = false
            // Hold the ban at INSERT after it has taken the member lock. Ordinary reads can still proceed.
            observer.createStatement().use { it.execute("LOCK TABLE punishments IN SHARE MODE") }
            val ban = async(Dispatchers.IO) { fixtures.ban(opener, product) }
            fixtures.access.awaitLockWait()
            val submission = async(Dispatchers.IO) { store.open(fixtures.newTicket(opener, product)) }
            awaitMemberLockWait(observer)
            observer.rollback()
            ban to submission
        }
        ban.await()
        assertEquals(OpenResult.Banned, submission.await())
    }

    private suspend fun awaitMemberLockWait(observer: Connection) = withTimeout(15_000) {
        observer.createStatement().use { statement ->
            val sql = "SELECT 1 FROM pg_locks WHERE database = (SELECT oid FROM pg_database WHERE datname = current_database()) " +
                "AND locktype = 'advisory' AND NOT granted"
            while (!statement.executeQuery(sql).use { it.next() }) delay(10)
        }
    }

    @Test
    fun `the third open ticket of a user is refused and another user is not affected`() {
        open()
        open()

        assertEquals(OpenResult.LimitReached(2), runBlocking { store.open(fixtures.newTicket(opener, product)) })
        assertIs<OpenResult.Opened>(runBlocking { store.open(fixtures.newTicket(opener + 1, product)) })
    }

    @Test
    fun `closing a ticket frees a place under the limit`() {
        open()
        val second = openLive()
        assertIs<OpenResult.LimitReached>(runBlocking { store.open(fixtures.newTicket(opener, product)) })

        close(second)

        assertIs<OpenResult.Opened>(runBlocking { store.open(fixtures.newTicket(opener, product)) })
    }

    @Test
    fun `two concurrent opens one below the limit let exactly one through`() {
        repeat(8) { round ->
            val user = 1_000L + round
            open(user)

            val results = runBlocking {
                List(2) { async(Dispatchers.Default) { store.open(fixtures.newTicket(user, product)) } }.awaitAll()
            }

            assertEquals(1, results.count { it is OpenResult.Opened }, "round $round: $results")
            assertEquals(1, results.count { it is OpenResult.LimitReached }, "round $round: $results")
        }
    }

    @Test
    fun `a discarded pending ticket frees its place and an open one is never discarded`() {
        val pending = open()
        val live = openLive()

        assertTrue(runBlocking { store.discard(pending.id) })
        assertFalse(runBlocking { store.discard(live.id) })
        assertNull(runBlocking { store.find(pending.id) })
        assertNotNull(runBlocking { store.find(live.id) })
    }

    @Test
    fun `pending tickets older than the age are dropped and younger ones stay`() {
        val old = open()
        clock.advance(Duration.ofMinutes(11))
        val young = open(opener + 1)

        assertEquals(1, runBlocking { store.discardStalePending(Duration.ofMinutes(10)) })

        assertNull(runBlocking { store.find(old.id) })
        assertNotNull(runBlocking { store.find(young.id) })
    }

    @Test
    fun `a claim is recorded once and a second claim changes nothing`() {
        val ticket = openLive()

        val first = assertIs<TicketChange.Changed>(claim(ticket))
        val second = assertIs<TicketChange.Unchanged>(claim(ticket, by = staff + 1))

        assertNotNull(first.ticket.claimedBySubject)
        assertEquals(first.ticket.claimedBySubject, second.ticket.claimedBySubject)
        assertEquals(listOf("ticket.claim"), history(ticket).map { it.action.value })
    }

    @Test
    fun `a pending or missing ticket cannot be claimed`() {
        val pending = open()

        assertIs<TicketChange.Unchanged>(claim(pending))
        assertEquals(TicketChange.Missing, runBlocking {
            fixtures.audited.write(Actor.Staff(staff), fixtures.reason) { store.claim(it, 424242L, staff) }
        })
    }

    @Test
    fun `a close records one entry for the opener and a second close changes nothing`() {
        val ticket = openLive()
        clock.advance(Duration.ofHours(1))

        val closed = assertIs<TicketChange.Changed>(close(ticket)).ticket
        assertIs<TicketChange.Unchanged>(close(ticket))

        assertEquals(TicketStatus.CLOSED, closed.status)
        assertEquals(CloseKind.STAFF, closed.closeKind)
        assertEquals(TranscriptState.PENDING, closed.transcriptState)
        assertEquals(clock.instant(), closed.closedAt)
        assertNotNull(closed.closedBySubject)
        val entries = history(ticket)
        assertEquals(listOf("ticket.close"), entries.map { it.action.value })
        assertEquals(closed.openerSubject, entries.single().affectedSubject)
        assertEquals(mapOf<String, String?>("ticket" to "${ticket.id}", "kind" to "STAFF"), entries.single().after?.values)
    }

    @Test
    fun `the bot closes on its own without a closing staff member`() {
        val ticket = openLive()

        val closed = assertIs<TicketChange.Changed>(close(ticket, by = null, kind = CloseKind.INACTIVITY)).ticket

        assertNull(closed.closedBySubject)
        assertEquals(CloseKind.INACTIVITY, closed.closeKind)
        assertEquals(listOf(ticket.id), runBlocking { store.pendingTranscripts() }.map { it.id })
    }

    @Test
    fun `a message clears the warning and only a staff message sets the first reply once`() {
        val ticket = openLive()
        val thread = assertNotNull(ticket.threadId)
        clock.advance(Duration.ofHours(50))
        assertTrue(runBlocking { store.warn(ticket.id) })
        assertFalse(runBlocking { store.warn(ticket.id) }, "a ticket is warned once")

        clock.advance(Duration.ofMinutes(5))
        assertTrue(runBlocking { store.touch(thread, authorIsStaff = false) })
        val afterUser = assertNotNull(runBlocking { store.find(ticket.id) })
        assertNull(afterUser.warnedAt)
        assertNull(afterUser.firstStaffReplyAt)
        assertEquals(clock.instant(), afterUser.lastActivityAt)

        clock.advance(Duration.ofMinutes(5))
        runBlocking { store.touch(thread, authorIsStaff = true) }
        val reply = assertNotNull(assertNotNull(runBlocking { store.find(ticket.id) }).firstStaffReplyAt)
        clock.advance(Duration.ofMinutes(5))
        runBlocking { store.touch(thread, authorIsStaff = true) }
        assertEquals(reply, assertNotNull(runBlocking { store.find(ticket.id) }).firstStaffReplyAt)
    }

    @Test
    fun `a message in a closed or unknown thread touches nothing`() {
        val ticket = openLive()
        close(ticket)

        assertFalse(runBlocking { store.touch(assertNotNull(ticket.threadId), authorIsStaff = false) })
        assertFalse(runBlocking { store.touch(31337L, authorIsStaff = false) })
    }

    @Test
    fun `a ticket is due for a warning at the configured idle time and not a minute before`() {
        val ticket = openLive()

        clock.advance(Duration.ofHours(48).minusMinutes(1))
        assertEquals(emptyList(), runBlocking { store.dueForWarning(48) })

        clock.advance(Duration.ofMinutes(1))
        assertEquals(listOf(ticket.id), runBlocking { store.dueForWarning(48) }.map { it.id })

        runBlocking { store.warn(ticket.id) }
        assertEquals(emptyList(), runBlocking { store.dueForWarning(48) }, "a warned ticket is not warned again")
    }

    @Test
    fun `a warned ticket is due for closing only after the close time`() {
        val ticket = openLive()
        clock.advance(Duration.ofHours(48))
        runBlocking { store.warn(ticket.id) }

        clock.advance(Duration.ofHours(24).minusMinutes(1))
        assertEquals(emptyList(), runBlocking { store.dueForClose(24) })

        clock.advance(Duration.ofMinutes(1))
        assertEquals(listOf(ticket.id), runBlocking { store.dueForClose(24) }.map { it.id })
    }

    @Test
    fun `only the opener rates a closed ticket, once, from one to five`() {
        val ticket = openLive()
        assertEquals(RatingOutcome.Refused, runBlocking { store.rate(ticket.id, opener, 5) }, "a ticket still open")
        close(ticket)

        assertEquals(RatingOutcome.Refused, runBlocking { store.rate(ticket.id, opener + 1, 5) })
        assertEquals(RatingOutcome.Refused, runBlocking { store.rate(ticket.id, opener, 6) })
        assertEquals(RatingOutcome.Refused, runBlocking { store.rate(ticket.id, opener, 0) })
        assertEquals(RatingOutcome.Rated, runBlocking { store.rate(ticket.id, opener, 4) })
        assertEquals(RatingOutcome.AlreadyRated, runBlocking { store.rate(ticket.id, opener, 1) })
        assertEquals(4, assertNotNull(runBlocking { store.find(ticket.id) }).rating)
    }

    @Test
    fun `reply times are the median and 90th percentile of the worked example`() {
        for ((user, minutes) in listOf(710L to 10L, 711L to 20L, 712L to 60L)) {
            val ticket = openLive(user, store)
            clock.advance(Duration.ofMinutes(minutes))
            runBlocking { store.touch(assertNotNull(ticket.threadId), authorIsStaff = true) }
        }
        close(openLive(713L), by = staff)
        claim(openLive(714L), by = staff + 1)

        val stats = runBlocking { store.stats(clock.instant().minus(Duration.ofDays(1))) }

        assertEquals(Duration.ofMinutes(20), stats.medianFirstReply)
        assertEquals(Duration.ofMinutes(52), stats.p90FirstReply)
        assertEquals(5, stats.opened)
        assertEquals(1, stats.closed)
        assertEquals(listOf(StaffTicketCount(staff, 0, 1), StaffTicketCount(staff + 1, 1, 0)), stats.staff.sortedBy { it.staffDiscordId })
    }

    @Test
    fun `stats leave out tickets before the window and tickets that were never opened`() {
        open(720L)
        openLive(721L)
        clock.advance(Duration.ofDays(40))
        openLive(722L)
        open(723L)

        val stats = runBlocking { store.stats(clock.instant().minus(Duration.ofDays(30))) }

        assertEquals(1, stats.opened)
        assertNull(stats.medianFirstReply)
    }
}
