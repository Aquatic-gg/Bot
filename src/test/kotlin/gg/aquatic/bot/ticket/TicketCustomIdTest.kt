package gg.aquatic.bot.ticket

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TicketCustomIdTest {
    @Test
    fun `every id the bot builds parses back to its action`() {
        assertEquals(TicketCustomId.Action.Open, TicketCustomId.parse(TicketCustomId.open()))
        assertEquals(TicketCustomId.Action.Claim(42), TicketCustomId.parse(TicketCustomId.claim(42)))
        assertEquals(TicketCustomId.Action.Close(Long.MAX_VALUE / 10), TicketCustomId.parse(TicketCustomId.close(Long.MAX_VALUE / 10)))
        assertEquals(TicketCustomId.Action.Rate(7, 5), TicketCustomId.parse(TicketCustomId.rate(7, 5)))
    }

    @Test
    fun `a malformed id is refused instead of being acted on`() {
        val hostile = listOf(
            "ticket:close:abc",
            "ticket:close:",
            "ticket:close:-1",
            "ticket:close:+1",
            "ticket:close:0",
            "ticket:close:99999999999999999999",
            "ticket:close:9223372036854775807",
            "ticket:close:1:2",
            "ticket:claim",
            "ticket:open:1",
            "ticket:rate:1",
            "ticket:rate:1:0",
            "ticket:rate:1:6",
            "ticket:rate:1:4294967297",
            "ticket:rate:x:3",
            "ticket:purge:1",
            "ticket:",
            "ticket",
            "tickets:close:1",
            "close:1",
            "",
        )

        hostile.forEach { assertNull(TicketCustomId.parse(it), it) }
    }

    @Test
    fun `an id of another feature is not a ticket id`() {
        assertFalse(TicketCustomId.isTicket("panel:refresh"))
        assertFalse(TicketCustomId.isTicket("tickets:open"))
        assertTrue(TicketCustomId.isTicket("ticket:purge:1"))
        assertTrue(TicketCustomId.isTicket("ticket"))
    }
}
