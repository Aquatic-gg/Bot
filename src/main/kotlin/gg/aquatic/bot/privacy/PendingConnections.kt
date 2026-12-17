package gg.aquatic.bot.privacy

import gg.aquatic.bot.marketplace.ListingRef
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64

internal class PendingConnections(private val hex: Boolean = false) {
    private val random = SecureRandom()
    private val pending = mutableMapOf<String, Connection>()

    class Connection(val guild: Long, val member: Long, val expires: Instant, val listing: ListingRef?)

    @Synchronized
    fun issue(guild: Long, member: Long, now: Instant, listing: ListingRef? = null): String? {
        pending.values.removeIf { it.member == member || it.expires <= now }
        if (pending.size >= 4096) return null
        val state = if (hex) ByteArray(16).also(random::nextBytes).toHexString()
        else Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))
        pending[state] = Connection(guild, member, now.plusSeconds(300), listing)
        return state
    }

    @Synchronized
    fun forget(member: Long) {
        pending.values.removeIf { it.member == member }
    }

    @Synchronized
    fun consume(state: String, now: Instant) = pending.remove(state)?.takeIf { it.expires > now }

    @Synchronized
    fun matches(state: String, guild: Long, member: Long, now: Instant): Boolean =
        pending[state]?.let { it.guild == guild && it.member == member && it.expires > now } == true

    @Synchronized
    fun consume(state: String, guild: Long, member: Long, now: Instant): ListingRef? =
        if (matches(state, guild, member, now)) pending.remove(state)?.listing else null
}
