package gg.aquatic.bot.reconcile

/** Withholds roles from [userId]: those of [productId], or all of them when it is null. */
data class AccessBlock(val userId: Long, val productId: Long?)
