package gg.aquatic.bot.license

/** Asks for one member's roles to be reconciled; called only after the change that prompted it has committed. */
fun interface ReconcileTrigger {
    suspend fun enqueue(userId: Long)

    companion object {
        val None = ReconcileTrigger { }
    }
}
