package gg.aquatic.bot.stats.fetch

import java.net.Inet4Address
import java.net.InetAddress

/** Whether an address may be contacted: only globally routable ones, never the host's own network or a metadata endpoint. */
object PublicAddressPolicy {
    fun isPublic(address: InetAddress): Boolean {
        val bytes = address.address
        return if (address is Inet4Address) isPublicV4(bytes, 0) else isPublicV6(bytes)
    }

    private fun isPublicV4(bytes: ByteArray, offset: Int): Boolean {
        val a = bytes[offset].toInt() and 0xFF
        val b = bytes[offset + 1].toInt() and 0xFF
        val c = bytes[offset + 2].toInt() and 0xFF
        return when {
            a == 0 || a == 10 || a == 127 -> false
            a >= 224 -> false // multicast, reserved and the broadcast address
            a == 100 && b in 64..127 -> false // carrier-grade NAT
            a == 169 && b == 254 -> false
            a == 172 && b in 16..31 -> false
            a == 192 && b == 168 -> false
            a == 192 && b == 0 && (c == 0 || c == 2) -> false
            a == 198 && b in 18..19 -> false // benchmarking
            a == 198 && b == 51 && c == 100 -> false
            a == 203 && b == 0 && c == 113 -> false
            else -> true
        }
    }

    // An IPv6 address that wraps an IPv4 one is as public as the IPv4 address inside it.
    private fun isPublicV6(bytes: ByteArray): Boolean {
        val first = bytes[0].toInt() and 0xFF
        val second = bytes[1].toInt() and 0xFF
        return when {
            bytes.take(12).all { it == ZERO } -> isPublicV4(bytes, 12) // unspecified, loopback, IPv4-compatible
            bytes.take(10).all { it == ZERO } && bytes[10] == FF && bytes[11] == FF -> isPublicV4(bytes, 12)
            first == 0x00 && second == 0x64 && bytes[2] == 0xFF.toByte() && bytes[3] == 0x9B.toByte() &&
                bytes.slice(4..11).all { it == ZERO } -> isPublicV4(bytes, 12)
            first == 0x20 && second == 0x02 -> isPublicV4(bytes, 2) // 6to4
            first == 0xFF -> false // multicast
            (first and 0xFE) == 0xFC -> false // unique local fc00::/7
            first == 0xFE && (second and 0xC0) >= 0x80 -> false // link-local fe80::/10 and the retired site-local fec0::/10
            first == 0x20 && second == 0x01 && bytes[2] == 0x0D.toByte() && bytes[3] == 0xB8.toByte() -> false // documentation
            first == 0x01 && second == 0x00 && bytes.slice(2..7).all { it == ZERO } -> false // discard-only
            else -> true
        }
    }

    private const val ZERO: Byte = 0
    private const val FF: Byte = -1
}
