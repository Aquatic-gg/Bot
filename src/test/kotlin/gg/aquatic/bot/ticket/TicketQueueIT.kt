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
import gg.aquatic.bot.product.ProductTable
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.QueryBuilder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.Tag
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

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
    fun `an erased claimer leaves a claimed ticket with an assignee that has no user id`() {
        val claimed = open(731L)
        val unclaimed = open(732L)
        runBlocking {
            fixtures.audited.write(Actor.Staff(612L), fixtures.reason) { store.claim(it, claimed.id, 612L) }
            fixtures.audited.write(Actor.Staff(612L), fixtures.reason) { store.close(it, claimed.id, 612L, CloseKind.STAFF) }
            assertEquals(ErasureResult.ERASED, erasure.confirm(erasure.request(612L), STAFF, true))
        }
        lookup = { mapOf(612L to "Gone") }

        val closed = list(TicketQueueFilter(state = TicketQueueFilter.State.CLOSED))
        val open = list()

        assertEquals(TicketPage.Member(null, null), closed.tickets.single().assignee)
        assertEquals(unclaimed.id, open.tickets.single().id)
        assertNull(open.tickets.single().assignee)
        val assignee = ticketRow(closed).getValue("assignee").jsonObject
        assertEquals(JsonNull, assignee.getValue("userId"))
        assertEquals(JsonNull, assignee.getValue("displayName"))
        assertEquals(JsonNull, ticketRow(open).getValue("assignee"))
    }

    @Test
    fun `a filter nothing can satisfy answers an empty page`() {
        open(741L)
        val other = fixtures.product("wings")

        assertEquals(emptyList(), list(TicketQueueFilter(assigneeId = 999_999L)).tickets)
        assertEquals(emptyList(), list(TicketQueueFilter(categoryId = 123L)).tickets)
        assertEquals(emptyList(), list(TicketQueueFilter(productId = other, categoryId = 123L)).tickets)
    }

    @Test
    fun `every indexed filter is served by its index and never by a walk of the primary key`() {
        val rare = fixtures.product("rare")
        val wings = fixtures.product("wings")
        val scarce = fixtures.product("scarce")
        val scarcer = fixtures.product("scarcer")
        runBlocking {
            fixtures.database.transaction {
                ProductTable.update({ ProductTable.id eq rare }) { it[ticketCategoryId] = CATEGORY }
                ProductTable.update({ ProductTable.id inList listOf(scarce, scarcer) }) { it[ticketCategoryId] = MULTI_CATEGORY }
                exec("INSERT INTO subjects (discord_user_id) VALUES (1), (2)", explicitStatementType = StatementType.INSERT)
                exec(
                    """
                    INSERT INTO tickets (opener_subject, product_id, status, priority, mc_version, server_software, plugin_version,
                                         opened_at, last_activity_at, claimed_by_subject)
                    SELECT (SELECT id FROM subjects WHERE discord_user_id = 1),
                           CASE WHEN n % 50 = 0 THEN $rare WHEN n % 70 = 0 THEN $scarce WHEN n % 90 = 0 THEN $scarcer WHEN n % 2 = 0 THEN $crates ELSE $wings END,
                           CASE WHEN n % 60 = 0 THEN 'OPEN' ELSE 'CLOSED' END,
                           'NORMAL', '1.21.4', 'Paper', '4.2.0',
                           now() - n * interval '1 minute', now() - n * interval '1 minute',
                           CASE WHEN n % 50 = 1 THEN (SELECT id FROM subjects WHERE discord_user_id = 2) END
                    FROM generate_series(1, 6000) n
                    """.trimIndent(),
                    explicitStatementType = StatementType.INSERT,
                )
                exec("ANALYZE tickets", explicitStatementType = StatementType.OTHER)
            }
        }
        val cases = mapOf(
            "open" to (TicketQueueFilter() to listOf("tickets_activity", "tickets_open_by_opener")),
            "closed and product" to (TicketQueueFilter(TicketQueueFilter.State.CLOSED, productId = rare) to listOf("tickets_status_product")),
            "closed and category" to (TicketQueueFilter(TicketQueueFilter.State.CLOSED, categoryId = CATEGORY) to listOf("tickets_status_product")),
            "closed and assignee" to (TicketQueueFilter(TicketQueueFilter.State.CLOSED, assigneeId = 2L) to listOf("tickets_status_claimer")),
            "opener in any state" to (TicketQueueFilter(TicketQueueFilter.State.ANY, openerId = 2L) to listOf("tickets_opener_newest")),
            "opener on closed" to (TicketQueueFilter(TicketQueueFilter.State.CLOSED, openerId = 2L) to listOf("tickets_opener_newest")),
        )

        for ((name, case) in cases) {
            val (filter, indexes) = case
            val plan = explain(filter)

            assertTrue(indexes.any { it in plan }, "$name should use one of $indexes:\n$plan")
            assertFalse("tickets_pkey" in plan, "$name walks the primary key:\n$plan")
            assertFalse("Seq Scan on tickets" in plan, "$name scans the table:\n$plan")
        }

        val several = TicketQueueFilter(TicketQueueFilter.State.CLOSED, categoryId = MULTI_CATEGORY)
        val streams = explainStreams(emptyList(), listOf("CLOSED"), setOf(scarce, scarcer))
        assertEquals(2, streams.size)
        for (plan in streams) {
            assertTrue("tickets_status_product" in plan, "a product stream should use its index:\n$plan")
            assertFalse("tickets_pkey" in plan, "a product stream walks the primary key:\n$plan")
        }
        val any = listOf("OPEN", "CLOSED")
        val byProduct = explainStreams(emptyList(), any, setOf(rare))
        val byAssignee = explainStreams(listOf(TicketTable.claimedBySubject eq 2L), any, null)
        assertEquals(2, byProduct.size)
        assertEquals(2, byAssignee.size)
        for (plan in byProduct) assertTrue("tickets_status_product" in plan && "tickets_pkey" !in plan, "an any stream walks its index:\n$plan")
        for (plan in byAssignee) assertTrue("tickets_status_claimer" in plan && "tickets_pkey" !in plan, "an any stream walks its index:\n$plan")
        for (filter in listOf(TicketQueueFilter(TicketQueueFilter.State.ANY, productId = rare), TicketQueueFilter(TicketQueueFilter.State.ANY, assigneeId = 2L))) {
            val anyPage = explain(filter)
            assertTrue("Index Cond: (id = ANY" in anyPage, "the any page should fetch its few ids by key:\n$anyPage")
            assertFalse("Seq Scan on tickets" in anyPage, "the any page scans the table:\n$anyPage")
        }
        val page = explain(several)
        assertTrue("Index Cond: (id = ANY" in page, "the page should fetch its few ids by key:\n$page")
        assertFalse("product_id = ANY" in page, "the page filters products over a walk:\n$page")
        assertFalse("Seq Scan on tickets" in page, "the page scans the table:\n$page")
        val rows = runBlocking { fixtures.database.transaction { TicketStore.queuePage(this, several, null, 50) } }
        assertEquals(50, rows.size)
        assertEquals(rows.map { it.id }.sortedDescending(), rows.map { it.id })
        assertTrue(rows.all { it.productId in setOf(scarce, scarcer) })
    }

    private fun explainStreams(conditions: List<Op<Boolean>>, statuses: List<String>, products: Set<Long>?): List<String> = runBlocking {
        fixtures.database.transaction {
            TicketStore.idStreams(conditions, statuses, products, 26).map { query ->
                val lines = mutableListOf<String>()
                exec("EXPLAIN ${query.prepareSQL(QueryBuilder(false))}", explicitStatementType = StatementType.SELECT) { rs ->
                    while (rs.next()) lines += rs.getString(1)
                }
                lines.joinToString("\n")
            }
        }
    }

    private fun explain(filter: TicketQueueFilter): String = runBlocking {
        fixtures.database.transaction {
            val query = assertNotNull(TicketStore.queueQuery(this, filter, null, 26))
            val lines = mutableListOf<String>()
            exec("EXPLAIN ${query.prepareSQL(QueryBuilder(false))}", explicitStatementType = StatementType.SELECT) { rs ->
                while (rs.next()) lines += rs.getString(1)
            }
            lines.joinToString("\n")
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

    @Test
    fun `an id finds a closed ticket in any state, an unknown id and a pending ticket give an empty page`() {
        val ticket = open(951L)
        runBlocking { fixtures.audited.write(Actor.Staff(STAFF), fixtures.reason) { store.close(it, ticket.id, STAFF, CloseKind.STAFF) } }
        val pending = assertIs<OpenResult.Opened>(runBlocking { store.open(fixtures.newTicket(952L, crates)) }).ticket
        val anyState = TicketQueueFilter.State.ANY

        assertEquals(listOf(ticket.id), list(TicketQueueFilter(anyState, ticketId = ticket.id)).tickets.map { it.id })
        assertEquals(emptyList(), list(TicketQueueFilter(TicketQueueFilter.State.OPEN, ticketId = ticket.id)).tickets)
        assertEquals(emptyList(), list(TicketQueueFilter(anyState, ticketId = 987_654L)).tickets)
        assertEquals(emptyList(), list(TicketQueueFilter(anyState, ticketId = pending.id)).tickets)
    }

    @Test
    fun `an opener lists open and closed tickets newest first across pages and never another member's`() {
        val first = open(961L)
        val other = open(962L)
        val second = open(961L)
        runBlocking { fixtures.audited.write(Actor.Staff(STAFF), fixtures.reason) { store.close(it, first.id, STAFF, CloseKind.STAFF) } }
        val third = open(961L)
        val filter = TicketQueueFilter(TicketQueueFilter.State.ANY, openerId = 961L)

        val one = list(filter, limit = 2)
        val two = list(filter, before = one.nextBefore, limit = 2)

        assertEquals(listOf(third.id, second.id), one.tickets.map { it.id })
        assertEquals(listOf(first.id), two.tickets.map { it.id })
        assertNull(two.nextBefore)
        assertFalse(other.id in (one.tickets + two.tickets).map { it.id })
        assertEquals(emptyList(), list(TicketQueueFilter(TicketQueueFilter.State.ANY, openerId = 999_999L)).tickets)
    }

    @Test
    fun `any state on one product merges open and closed tickets newest first across pages without a pending one`() {
        val claim = { id: Long -> runBlocking { fixtures.audited.write(Actor.Staff(STAFF), fixtures.reason) { store.claim(it, id, STAFF) } } }
        val close = { id: Long -> runBlocking { fixtures.audited.write(Actor.Staff(STAFF), fixtures.reason) { store.close(it, id, STAFF, CloseKind.STAFF) } } }
        val unclaimed = open(991L)
        val claimedOpen = open(992L).also { claim(it.id) }
        val claimedClosed = open(993L).also { claim(it.id); close(it.id) }
        val closed = open(994L).also { close(it.id) }
        val pending = assertIs<OpenResult.Opened>(runBlocking { store.open(fixtures.newTicket(995L, crates)) }).ticket
        val newest = open(996L).also { claim(it.id) }
        val elsewhere = fixtures.product("wings")
        runBlocking { store.open(fixtures.newTicket(997L, elsewhere)) }

        fun pages(filter: TicketQueueFilter): List<TicketPage> {
            val result = mutableListOf(list(filter, limit = 2))
            while (result.last().nextBefore != null) result += list(filter, before = result.last().nextBefore, limit = 2)
            return result
        }
        val all = pages(TicketQueueFilter(TicketQueueFilter.State.ANY, productId = crates))
        val claimed = pages(TicketQueueFilter(TicketQueueFilter.State.ANY, productId = crates, assigneeId = STAFF))

        assertEquals(listOf(listOf(newest.id, closed.id), listOf(claimedClosed.id, claimedOpen.id), listOf(unclaimed.id)), all.map { page -> page.tickets.map { it.id } })
        assertEquals(listOf(listOf(newest.id, claimedClosed.id), listOf(claimedOpen.id)), claimed.map { page -> page.tickets.map { it.id } })
        assertFalse(pending.id in (all + claimed).flatMap { page -> page.tickets.map { it.id } })
        assertNull(all.last().nextBefore)
        assertNull(claimed.last().nextBefore)
    }

    @Test
    fun `an erased opener is never matched by the id it had`() {
        val ticket = open(971L)
        runBlocking {
            fixtures.audited.write(Actor.Staff(STAFF), fixtures.reason) { store.close(it, ticket.id, STAFF, CloseKind.STAFF) }
            erasure.transcripts.save(ticket, ThreadHistory(listOf(TranscriptLine(fixtures.clock.instant(), "Sam", "hello", authorId = 971L)), truncated = false))
            erasure.transcripts.settle(ticket.id, TranscriptState.DELIVERED)
            assertEquals(ErasureResult.ERASED, erasure.confirm(erasure.request(971L), STAFF, true))
        }

        assertEquals(emptyList(), list(TicketQueueFilter(TicketQueueFilter.State.ANY, openerId = 971L)).tickets)
    }

    @Test
    fun `an id and an opener are recorded as kinds, never as values`() {
        val ticket = open(981L)

        list(TicketQueueFilter(TicketQueueFilter.State.ANY, ticketId = ticket.id, openerId = 981L))

        val event = trail.of(StaffAuditAction.TICKET_LIST).single()
        assertEquals("state,id,opener", event.detail)
    }

    private companion object {
        const val STAFF = 500L
        const val GUILD = 77L
        const val CATEGORY = 5151L
        const val MULTI_CATEGORY = 5252L
        const val PATH = "/api/v1/admin/tickets/search"
    }
}
