package gg.aquatic.bot.reconcile

/** Source of the users a license is shared with; called inside the state-loading transaction. */
fun interface SubuserGrants {
    fun all(): List<SubuserGrant>

    companion object {
        val None = SubuserGrants { emptyList() }
    }
}
