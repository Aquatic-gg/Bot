package gg.aquatic.bot.reconcile

/** Role changes that bring one member to their desired roles. */
data class RoleDiff(val add: Set<Long>, val remove: Set<Long>) {
    val isEmpty: Boolean get() = add.isEmpty() && remove.isEmpty()

    companion object {
        /** Compares only within [managed]: a role outside it is never added and never removed. */
        fun between(current: Set<Long>, desired: Set<Long>, managed: Set<Long>): RoleDiff {
            val wanted = desired.intersect(managed)
            return RoleDiff(
                add = wanted - current,
                remove = current.intersect(managed) - wanted,
            )
        }
    }
}
