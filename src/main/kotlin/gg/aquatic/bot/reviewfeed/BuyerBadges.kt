package gg.aquatic.bot.reviewfeed

import gg.aquatic.bot.license.LicenseStatus
import gg.aquatic.bot.license.LicenseTable
import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.marketplace.store.MarketplacePurchaseTable
import gg.aquatic.bot.marketplace.store.PurchaseLinkStatus
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.verify.review.ReviewStatus
import gg.aquatic.bot.verify.review.VerificationReviewTable
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.selectAll

/**
 * The badge rule: the author holds an ACTIVE license of the product that is linked to a purchase of theirs (active, or ended
 * by expiry) or to an approved proof whose payment is theirs. A refunded purchase, a revoked or refunded license or one that
 * staff suspended takes the badge away, so the rule is judged on every pass and never remembered.
 */
class BuyerBadges(private val database: Database) : BuyerBadgeSource {
    override suspend fun verified(
        marketplace: Marketplace,
        listing: ListingRef,
        reviewerRefs: Collection<String>,
        manualPayments: Map<String, String>,
    ): Set<String> {
        if (reviewerRefs.isEmpty()) return emptySet()
        return database.transaction {
            val bought = reviewerRefs.distinct().chunked(CHUNK).flatMapTo(HashSet()) { chunk ->
                (MarketplacePurchaseTable innerJoin LicenseTable).selectAll()
                    .where {
                        (MarketplacePurchaseTable.marketplace eq marketplace.name) and
                            (MarketplacePurchaseTable.productId eq listing.productId) and
                            (MarketplacePurchaseTable.buyerRef inList chunk) and
                            (MarketplacePurchaseTable.state inList PURCHASE_STATES) and
                            (LicenseTable.status eq LicenseStatus.ACTIVE.name) and
                            (LicenseTable.staffSuspended eq false)
                    }
                    .map { it[MarketplacePurchaseTable.buyerRef] }
            }
            val approved = manualPayments.values.distinct().chunked(CHUNK).flatMapTo(HashSet()) { chunk ->
                (VerificationReviewTable innerJoin LicenseTable).selectAll()
                    .where {
                        (VerificationReviewTable.marketplace eq marketplace.name) and
                            (VerificationReviewTable.productId eq listing.productId) and
                            (VerificationReviewTable.status eq ReviewStatus.APPROVED.name) and
                            (VerificationReviewTable.paymentRef inList chunk) and
                            (LicenseTable.status eq LicenseStatus.ACTIVE.name) and
                            (LicenseTable.staffSuspended eq false)
                    }
                    .mapNotNull { it[VerificationReviewTable.paymentRef] }
            }
            bought + manualPayments.filterValues { it in approved }.keys
        }
    }

    private companion object {
        const val CHUNK = 500
        val PURCHASE_STATES = listOf(PurchaseLinkStatus.ACTIVE.name, PurchaseLinkStatus.EXPIRED.name)
    }
}
