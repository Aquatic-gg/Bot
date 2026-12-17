package gg.aquatic.bot.privacy

/**
 * In the single bot process a lookup can be in flight before there is any database row to lock.
 * Register its participants together. Only an erasure needs exclusive access.
 */
class MemberOperations {
    private val active = mutableMapOf<Long, Int>()
    private val erasing = mutableSetOf<Long>()
    internal val connections = PendingConnections()
    internal val voxel = PendingConnections(hex = true)

    @Synchronized
    internal fun enter(vararg users: Long): AutoCloseable? {
        if (users.any { it in erasing }) return null
        for (user in users) active[user] = active.getOrDefault(user, 0) + 1
        return AutoCloseable { leave(users) }
    }

    @Synchronized
    private fun leave(users: LongArray) {
        for (user in users) {
            val remaining = active.getValue(user) - 1
            if (remaining == 0) active.remove(user) else active[user] = remaining
        }
    }

    @Synchronized
    internal fun beginErasure(user: Long): AutoCloseable? {
        if (user in active || !erasing.add(user)) return null
        connections.forget(user)
        voxel.forget(user)
        return AutoCloseable { synchronized(this) { erasing.remove(user) } }
    }
}
