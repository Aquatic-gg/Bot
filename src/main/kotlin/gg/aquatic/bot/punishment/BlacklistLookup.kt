package gg.aquatic.bot.punishment

/** The blacklist as a write needs it: answered from the transaction it is called in, so the check and the write share one snapshot. */
fun interface BlacklistLookup {
    /** True when [userId] has an active blacklist covering [productId], a global one included. */
    fun blacklisted(userId: Long, productId: Long): Boolean

    companion object {
        val None = BlacklistLookup { _, _ -> false }
    }
}
