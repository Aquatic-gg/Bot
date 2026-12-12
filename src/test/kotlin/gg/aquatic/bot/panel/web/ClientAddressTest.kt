package gg.aquatic.bot.panel.web

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ClientAddressTest {
    @Test
    fun `takes the hop the trusted proxy appended, not the one the client claimed`() {
        assertEquals("203.0.113.9", ClientAddress.rightmost("10.0.0.1, 198.51.100.7 ,203.0.113.9"))
    }

    @Test
    fun `a single entry is used as is`() {
        assertEquals("203.0.113.9", ClientAddress.rightmost("203.0.113.9"))
    }

    @Test
    fun `missing, blank and oversized values fall back to the peer`() {
        assertNull(ClientAddress.rightmost(null))
        assertNull(ClientAddress.rightmost("1.2.3.4, "))
        assertNull(ClientAddress.rightmost("x".repeat(65)))
    }
}
