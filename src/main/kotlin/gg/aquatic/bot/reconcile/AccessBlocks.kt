package gg.aquatic.bot.reconcile

/** Source of the staff blocks on users; called inside the state-loading transaction. */
fun interface AccessBlocks {
    fun all(): List<AccessBlock>

    /** The blocks on [userIds] alone, for the reconcile of one member; a store should read only those rows. */
    fun of(userIds: Collection<Long>): List<AccessBlock> = all().filter { it.userId in userIds }

    companion object {
        val None = AccessBlocks { emptyList() }
    }
}
