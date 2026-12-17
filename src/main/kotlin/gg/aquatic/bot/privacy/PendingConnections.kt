package gg.aquatic.bot.privacy

import java.security.SecureRandom
import java.time.Instant
import java.util.Base64

internal class PendingConnections {
    private val random = SecureRandom()
    private val pending = mutableMapOf<String, Connection>()

    class Connection(val guild: Long, val member: Long, val expires: Instant)

    @Synchronized
    fun issue(guild: Long, member: Long, now: Instant): String? {
        pending.values.removeIf { it.member == member || it.expires <= now }
        if (pending.size >= 4096) return null
        val state = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))
        pending[state] = Connection(guild, member, now.plusSeconds(300))
        return state
    }

    @Synchronized
    fun forget(member: Long) {
        pending.values.removeIf { it.member == member }
    }

    @Synchronized
    fun consume(state: String, now: Instant) = pending.remove(state)?.takeIf { it.expires > now }
}
