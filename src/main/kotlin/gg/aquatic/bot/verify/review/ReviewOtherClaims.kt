package gg.aquatic.bot.verify.review

import gg.aquatic.bot.audit.AuditScope
import gg.aquatic.bot.marketplace.link.OtherClaims
import gg.aquatic.bot.punishment.PaymentRef

/** Tells the purchase linker which payments a staff approval already gave to a member, so no second member can link them. */
class ReviewOtherClaims(private val reviews: ReviewStore) : OtherClaims {
    override fun claimantOf(scope: AuditScope, payment: PaymentRef): Long? = reviews.approvedClaimant(scope, payment)
}
