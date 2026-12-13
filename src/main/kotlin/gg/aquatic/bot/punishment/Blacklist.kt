package gg.aquatic.bot.punishment

/** What a verification asks before it links a payment to a member. */
interface Blacklist {
    /** True when [userId] has an active blacklist covering [productId], or any product when it is null. */
    suspend fun blocks(userId: Long, productId: Long?): Boolean

    /** True when [payment] is on the blacklist: it was named by a blacklist or a chargeback that is still in force. */
    suspend fun blocks(payment: PaymentRef): Boolean
}
