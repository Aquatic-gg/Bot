package gg.aquatic.bot.punishment

/**
 * The seam a purchase verification asks before it links [PaymentRef] to a member: a blacklisted member and a blacklisted
 * payment are both refused, so a banned buyer cannot come back with a new account or the same payment under another one.
 */
class VerificationGuard(private val blacklist: Blacklist) {
    /** [productId] is the product being verified, when it is known; without it any blacklist of the member counts. */
    suspend fun check(userId: Long, payment: PaymentRef, productId: Long? = null): VerificationVerdict = when {
        blacklist.blocks(userId, productId) -> VerificationVerdict.BlacklistedUser
        blacklist.blocks(payment) -> VerificationVerdict.BlacklistedPayment
        else -> VerificationVerdict.Allowed
    }
}
