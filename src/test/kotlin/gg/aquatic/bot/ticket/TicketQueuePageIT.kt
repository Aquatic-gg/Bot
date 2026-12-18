package gg.aquatic.bot.ticket

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.product.ProductTable
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.Tag
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Tag("integration")
class TicketQueuePageIT {
    private val fixtures = TicketFixtures()
    private val store = fixtures.store(maxOpen = 10)
    private val crates = fixtures.product("crates")
    private val wings = fixtures.product("wings")
    private var threads = 9_000_000_000L
    private var opener = 700L

    init {
        runBlocking {
            fixtures.database.transaction {
                ProductTable.update({ ProductTable.id eq crates }) { it[ticketCategoryId] = CATEGORY }
                ProductTable.update({ ProductTable.id eq wings }) { it[ticketCategoryId] = null }
            }
        }
    }

    private fun open(product: Long, live: Boolean = true, hoursLater: Long = 1): Ticket {
        fixtures.clock.advance(Duration.ofHours(hoursLater))
        val pending = assertIs<OpenResult.Opened>(runBlocking { store.open(fixtures.newTicket(opener++, product)) }).ticket
        return if (live) assertNotNull(runBlocking { store.attachThread(pending.id, threads++) }) else pending
    }

    private fun claim(ticket: Ticket, by: Long) = runBlocking {
        fixtures.audited.write(Actor.Staff(by), fixtures.reason) { store.claim(it, ticket.id, by) }
    }

    private fun close(ticket: Ticket) = runBlocking {
        fixtures.audited.write(Actor.Staff(STAFF), fixtures.reason) { store.close(it, ticket.id, STAFF, CloseKind.STAFF) }
    }

    private fun page(filter: TicketQueueFilter = TicketQueueFilter(), before: Long? = null, limit: Int = 50): List<QueueRow> =
        runBlocking { fixtures.database.transaction { TicketStore.queuePage(this, filter, before, limit) } }

    private fun ids(filter: TicketQueueFilter) = page(filter).map { it.id }

    private class Fixture(val closed: Ticket, val claimed: Ticket, val unclaimed: Ticket, val pending: Ticket, val latest: Ticket)

    private fun fixture(): Fixture {
        val closed = open(crates).also { claim(it, STAFF); close(it) }
        val claimed = open(crates).also { claim(it, STAFF + 1) }
        val unclaimed = open(wings)
        val pending = open(wings, live = false)
        val latest = open(crates)
        return Fixture(closed, claimed, unclaimed, pending, latest)
    }

    @Test
    fun `no state lists open tickets newest first and never a closed or pending one`() {
        val f = fixture()

        assertEquals(listOf(f.latest.id, f.unclaimed.id, f.claimed.id), ids(TicketQueueFilter()))
        assertEquals(listOf(f.closed.id), ids(TicketQueueFilter(state = TicketQueueFilter.State.CLOSED)))
        assertTrue(f.pending.id !in ids(TicketQueueFilter()) + ids(TicketQueueFilter(state = TicketQueueFilter.State.CLOSED)))
    }

    @Test
    fun `each filter and a combination return exactly the matching tickets`() {
        val f = fixture()

        assertEquals(listOf(f.latest.id, f.claimed.id), ids(TicketQueueFilter(productId = crates)))
        assertEquals(listOf(f.unclaimed.id), ids(TicketQueueFilter(productId = wings)))
        assertEquals(listOf(f.latest.id, f.claimed.id), ids(TicketQueueFilter(categoryId = CATEGORY)))
        assertEquals(emptyList(), ids(TicketQueueFilter(categoryId = CATEGORY + 1)))
        assertEquals(listOf(f.claimed.id), ids(TicketQueueFilter(assigneeId = STAFF + 1)))
        assertEquals(listOf(f.closed.id), ids(TicketQueueFilter(state = TicketQueueFilter.State.CLOSED, assigneeId = STAFF)))
        assertEquals(listOf(f.claimed.id), ids(TicketQueueFilter(openedBefore = f.unclaimed.openedAt)))
        assertEquals(listOf(f.claimed.id), ids(TicketQueueFilter(productId = crates, openedBefore = f.latest.openedAt)))
    }

    @Test
    fun `rows carry the ids and times and no ticket content`() {
        val f = fixture()

        val row = page().single { it.id == f.claimed.id }

        assertEquals(CATEGORY, row.categoryId)
        assertEquals(crates, row.productId)
        assertEquals(f.claimed.openedAt, row.openedAt)
        assertEquals(f.claimed.threadId, row.threadId)
        assertEquals(700L + 1, row.openerDiscordId)
        assertEquals(STAFF + 1, row.claimerDiscordId)
        assertTrue(row.claimed)
        assertNull(page().single { it.id == f.unclaimed.id }.claimerDiscordId)
        assertNull(page().single { it.id == f.unclaimed.id }.categoryId)
    }

    @Test
    fun `keyset pages concatenate to the whole list without a duplicate`() {
        val f = fixture()
        val all = listOf(f.latest.id, f.unclaimed.id, f.claimed.id)

        val first = page(limit = 2)
        val second = page(before = first.last().id, limit = 2)

        assertEquals(all.take(2), first.map { it.id })
        assertEquals(all.drop(2), second.map { it.id })
    }

    private companion object {
        const val STAFF = 111L
        const val CATEGORY = 900L
    }
}
