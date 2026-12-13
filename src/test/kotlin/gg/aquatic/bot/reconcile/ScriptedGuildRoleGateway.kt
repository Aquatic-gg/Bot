package gg.aquatic.bot.reconcile

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred

/** A [FakeGuildRoleGateway] whose member search can fail and whose first removal can be held until released. */
class ScriptedGuildRoleGateway(private val inner: FakeGuildRoleGateway) : GuildRoleGateway by inner {
    @Volatile
    var failingSearches = 0

    /** When set, the first removal signals [removalHeld] and waits for it before it is applied. */
    @Volatile
    var removalGate: CompletableDeferred<Unit>? = null
    val removalHeld = CompletableDeferred<Unit>()

    @Volatile
    var removalInterrupted = false

    override suspend fun membersWithAnyRole(roleIds: Set<Long>): Set<Long> {
        if (failingSearches > 0) {
            failingSearches--
            error("Discord could not list the members")
        }
        return inner.membersWithAnyRole(roleIds)
    }

    override suspend fun remove(userId: Long, roleId: Long, reason: String): RoleChangeResult {
        val gate = removalGate
        if (gate != null && removalHeld.complete(Unit)) {
            try {
                gate.await()
            } catch (cancelled: CancellationException) {
                removalInterrupted = true
                throw cancelled
            }
        }
        return inner.remove(userId, roleId, reason)
    }
}
