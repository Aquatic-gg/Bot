package gg.aquatic.bot.stats.fetch

import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PublicAddressPolicyTest {
    private fun public(literal: String) = PublicAddressPolicy.isPublic(InetAddress.getByName(literal))

    @Test
    fun `addresses of the host's own network and of metadata endpoints are refused`() {
        val refused = listOf(
            "127.0.0.1", "127.255.255.254", "10.1.2.3", "172.16.0.1", "172.31.0.1", "192.168.1.1", "169.254.169.254",
            "100.64.0.1", "100.127.255.254", "0.0.0.0", "0.1.2.3", "192.0.0.8", "198.18.0.1", "198.19.255.254",
            "224.0.0.1", "239.255.255.250", "240.0.0.1", "255.255.255.255",
            "::", "::1", "fe80::1", "febf::1", "fec0::1", "fd00::1", "fc00::1", "ff02::1", "2001:db8::1",
        )
        for (literal in refused) assertFalse(public(literal), "$literal must be refused")
    }

    @Test
    fun `an IPv6 address that wraps a private IPv4 one is judged by the IPv4 address inside`() {
        val refused = listOf(
            "::ffff:127.0.0.1", "::ffff:10.0.0.1", "::7f00:1", "::a9fe:a9fe", "64:ff9b::a9fe:a9fe", "64:ff9b::7f00:1", "2002:7f00:1::",
            "2002:a9fe:a9fe::1",
        )
        for (literal in refused) assertFalse(public(literal), "$literal must be refused")
    }

    @Test
    fun `public addresses are allowed, also at the edge of a private range and wrapped`() {
        val allowed = listOf(
            "1.1.1.1", "8.8.8.8", "172.15.255.255", "172.32.0.1", "100.63.255.255", "100.128.0.1", "198.20.0.1", "169.253.1.1",
            "2606:4700:4700::1111", "64:ff9b::808:808", "::ffff:8.8.8.8", "2002:808:808::1",
        )
        for (literal in allowed) assertTrue(public(literal), "$literal must be allowed")
    }
}
