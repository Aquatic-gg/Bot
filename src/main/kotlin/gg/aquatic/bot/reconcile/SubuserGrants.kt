package gg.aquatic.bot.reconcile

/** Source of the users a license is shared with; called inside the state-loading transaction. */
fun interface SubuserGrants {
    fun all(): List<SubuserGrant>

    /** The grants of [userId] alone, for the reconcile of one member; a store should read only those rows. */
    fun of(userId: Long): List<SubuserGrant> = all().filter { it.userId == userId }

    companion object {
        val None = SubuserGrants { emptyList() }
    }
}
