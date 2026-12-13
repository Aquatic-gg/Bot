package gg.aquatic.bot.panel.web

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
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

    @Test
    fun `with the proxy trusted the key is the rightmost hop, without it the peer`() {
        val forwarded = "1.1.1.1, 203.0.113.9"

        assertEquals("203.0.113.9", ClientAddress.of("10.0.0.1", forwarded, trustProxy = true))
        assertEquals("10.0.0.1", ClientAddress.of("10.0.0.1", forwarded, trustProxy = false))
        assertEquals("10.0.0.1", ClientAddress.of("10.0.0.1", null, trustProxy = true))
        assertEquals("10.0.0.1", ClientAddress.of("10.0.0.1", " ,", trustProxy = true))
    }

    @Test
    fun `an IPv6 client is keyed by its 64 bit prefix`() {
        val key = "2001:db8:1:2::/64"

        assertEquals(key, ClientAddress.key("2001:db8:1:2:aaaa:bbbb:cccc:dddd"))
        assertEquals(key, ClientAddress.key("2001:0db8:0001:0002::1"))
        assertEquals(key, ClientAddress.of("::1", "2001:db8:1:2:ffff::9", trustProxy = true))
        assertNotEquals(key, ClientAddress.key("2001:db8:1:3::1"))
        assertEquals("fe80:0:0:0::/64", ClientAddress.key("fe80::1%eth0"))
        assertEquals("0:0:0:0::/64", ClientAddress.key("0:0:0:0:0:0:0:1"))
    }

    @Test
    fun `an IPv4-mapped address is keyed as its IPv4 form`() {
        assertEquals("203.0.113.9", ClientAddress.key("::ffff:203.0.113.9"))
    }

    @Test
    fun `IPv4, host names and malformed values are left alone and never resolved`() {
        for (value in listOf("203.0.113.9", "example.com", "localhost", "a:b", "2001:db8::zz", "::1::2", "")) {
            assertEquals(value, ClientAddress.key(value), value)
        }
    }
}
