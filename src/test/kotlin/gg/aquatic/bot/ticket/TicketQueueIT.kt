package gg.aquatic.bot.ticket

import gg.aquatic.bot.api.staff.StaffJson
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.privacy.ErasureResult
import gg.aquatic.bot.privacy.ErasureService
import gg.aquatic.bot.staff.MemberNames
import gg.aquatic.bot.staff.audit.StaffAuditAction
import gg.aquatic.bot.testkit.RecordingAuditTrail
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.junit.jupiter.api.Tag
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@Tag("integration")
class TicketQueueIT {
    private val fixtures = TicketFixtures()
    private val store = fixtures.store(maxOpen = 10)
    private val crates = fixtures.product("crates")
    private val trail = RecordingAuditTrail()
    private val asked = mutableListOf<Set<Long>>()
    private var lookup: suspend (Set<Long>) -> Map<Long, String> = { emptyMap() }
    private val queue = TicketQueue(fixtures.database, trail, fixtures.clock, MemberNames { ids -> asked += ids; lookup(ids) }, GUILD)
    private val erasure = ErasureService(fixtures.database, fixtures.clock)
    private var threads = 9_000_000_000L

    private fun ticketRow(page: TicketPage): JsonObject =
        StaffJson.ticketPage(page, GUILD).getValue("tickets").jsonArray.single().jsonObject

    private fun open(opener: Long): Ticket {
        fixtures.clock.advance(Duration.ofHours(1))
        val pending = assertIs<OpenResult.Opened>(runBlocking { store.open(fixtures.newTicket(opener, crates)) }).ticket
        return assertNotNull(runBlocking { store.attachThread(pending.id, threads++) })
    }

    private fun list(filter: TicketQueueFilter = TicketQueueFilter(), before: Long? = null, limit: Int = 25): TicketPage =
        runBlocking { queue.list(Actor.Staff(STAFF), setOf(1L), filter, before, limit, PATH) }

    @Test
    fun `a page names its members with one lookup and a failing lookup leaves the names null`() {
        val first = open(701L)
        val second = open(702L)
        runBlocking { fixtures.audited.write(Actor.Staff(STAFF), fixtures.reason) { store.claim(it, second.id, STAFF) } }
        lookup = { mapOf(702L to "Second", STAFF to "Staffer") }

        val named = list()

        assertEquals(listOf(second.id, first.id), named.tickets.map { it.id })
        assertEquals(listOf(setOf(701L, 702L, STAFF)), asked)
        assertEquals(TicketPage.Member(702L, "Second"), named.tickets[0].opener)
        assertEquals(TicketPage.Member(STAFF, "Staffer"), named.tickets[0].assignee)
        assertEquals(TicketPage.Member(701L, null), named.tickets[1].opener)
        assertNull(named.tickets[1].assignee)

        lookup = { error("gateway down") }
        val failed = list()

        assertEquals(listOf(second.id, first.id), failed.tickets.map { it.id })
        assertNull(failed.tickets[0].opener.displayName)
    }

    @Test
    fun `pages concatenate and the last one has no continuation`() {
        val ids = (1..5).map { open(800L + it).id }.reversed()

        val one = list(limit = 2)
        val two = list(before = one.nextBefore, limit = 2)
        val three = list(before = two.nextBefore, limit = 2)

        assertEquals(ids, (one.tickets + two.tickets + three.tickets).map { it.id })
        assertEquals(ids[1], one.nextBefore)
        assertNull(three.nextBefore)
    }

    @Test
    fun `an erased opener has no user id and no channel link`() {
        val ticket = open(711L)
        runBlocking {
            fixtures.audited.write(Actor.Staff(STAFF), fixtures.reason) { store.close(it, ticket.id, STAFF, CloseKind.STAFF) }
            erasure.transcripts.save(ticket, ThreadHistory(listOf(TranscriptLine(fixtures.clock.instant(), "Sam", "hello", authorId = 711L)), truncated = false))
            erasure.transcripts.settle(ticket.id, TranscriptState.DELIVERED)
            assertEquals(ErasureResult.ERASED, erasure.confirm(erasure.request(711L), STAFF, true))
        }
        lookup = { mapOf(711L to "Gone") }

        val page = list(TicketQueueFilter(state = TicketQueueFilter.State.CLOSED))

        assertEquals(TicketPage.Member(null, null), page.tickets.single().opener)
        assertNull(page.tickets.single().threadId)
        assertEquals(emptyList(), asked)
        assertEquals(JsonNull, ticketRow(page).getValue("channelUrl"))
    }

    @Test
    fun `a ticket with a transcript and a log link exposes none of their text`() {
        fixtures.clock.advance(Duration.ofHours(1))
        val pending = assertIs<OpenResult.Opened>(
            runBlocking { store.open(NewTicket(721L, crates, "1.21.4", "Paper", "4.2.0", "https://mclo.gs/aBc1234")) },
        ).ticket
        val ticket = assertNotNull(runBlocking { store.attachThread(pending.id, threads++) })
        runBlocking {
            fixtures.audited.write(Actor.Staff(STAFF), fixtures.reason) { store.close(it, ticket.id, STAFF, CloseKind.STAFF) }
            erasure.transcripts.save(
                ticket,
                ThreadHistory(listOf(TranscriptLine(fixtures.clock.instant(), "Sam", "secret-message-text", listOf("secret-attachment"), 7L)), truncated = false),
            )
        }

        val page = list(TicketQueueFilter(state = TicketQueueFilter.State.CLOSED))
        val wire = StaffJson.ticketPage(page, GUILD)

        for (leaked in listOf("secret-message-text", "secret-attachment", "mclo.gs", "aBc1234", "1.21.4", "Paper", "4.2.0")) {
            assertFalse(leaked in wire.toString(), leaked)
        }
        assertEquals(
            setOf("id", "opener", "categoryId", "product", "state", "assignee", "openedAt", "lastActivityAt", "channelUrl"),
            ticketRow(page).keys,
        )
        assertEquals("https://discord.com/channels/$GUILD/${ticket.threadId}", ticketRow(page).getValue("channelUrl").jsonPrimitive.content)
    }

    @Test
    fun `the open and the closed page are planned without a sequential scan on tickets`() {
        for (status in listOf("OPEN", "CLOSED")) {
            val plan = runBlocking {
                fixtures.database.transaction {
                    exec("SELECT set_config('enable_seqscan', 'off', true)", explicitStatementType = StatementType.SELECT) { }
                    val lines = mutableListOf<String>()
                    exec("EXPLAIN SELECT id FROM tickets WHERE status = '$status' ORDER BY id DESC LIMIT 26", explicitStatementType = StatementType.SELECT) { rs ->
                        while (rs.next()) lines += rs.getString(1)
                    }
                    lines
                }
            }

            assertFalse(plan.any { "Seq Scan" in it }, plan.joinToString("\n"))
        }
    }

    @Test
    fun `an access is recorded with the filter kinds only`() {
        open(901L)

        list(TicketQueueFilter(assigneeId = 4242L, categoryId = 5151L))

        val event = trail.of(StaffAuditAction.TICKET_LIST).single()
        assertEquals("state,category,assignee", event.detail)
        assertNull(event.subjectId)
        assertEquals(PATH, event.path)
    }

    private companion object {
        const val STAFF = 500L
        const val GUILD = 77L
        const val PATH = "/api/v1/admin/tickets/search"
    }
}
