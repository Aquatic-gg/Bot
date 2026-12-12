package gg.aquatic.bot.reconcile

/** Source of the staff blocks on users; called inside the state-loading transaction. */
fun interface AccessBlocks {
    fun all(): List<AccessBlock>

    companion object {
        val None = AccessBlocks { emptyList() }
    }
}
