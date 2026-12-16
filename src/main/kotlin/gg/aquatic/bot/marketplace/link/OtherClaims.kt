package gg.aquatic.bot.marketplace.link

import gg.aquatic.bot.audit.AuditScope
import gg.aquatic.bot.punishment.PaymentRef

/**
 * Claims on a payment that live outside the purchase table, such as a payment a staff member approved by hand. The linker asks
 * it while it holds the payment's lock, so the answer cannot change under it.
 */
fun interface OtherClaims {
    /** The Discord id of the member another route gave [payment] to, or null when none did. */
    fun claimantOf(scope: AuditScope, payment: PaymentRef): Long?

    companion object {
        val None = OtherClaims { _, _ -> null }
    }
}
