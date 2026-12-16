package gg.aquatic.bot.reviewfeed

import gg.aquatic.bot.expiry.ExpiryFixture
import gg.aquatic.bot.license.LicenseStatus
import gg.aquatic.bot.license.LicenseTable
import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.marketplace.store.MarketplacePurchaseTable
import gg.aquatic.bot.marketplace.store.PurchaseLinkStatus
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.verify.review.ReviewStatus
import gg.aquatic.bot.verify.review.VerificationReviewTable
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.Tag
import kotlin.test.Test
import kotlin.test.assertEquals

@Tag("integration")
class BuyerBadgesIT {
    private val fixture = ExpiryFixture()
    private val product = fixture.product()
    private val listing = ListingRef(product, "100")
    private val badges = BuyerBadges(fixture.database)
    private var holders = 0L

    private fun purchase(
        buyer: String,
        state: PurchaseLinkStatus,
        license: LicenseStatus = LicenseStatus.ACTIVE,
        productId: Long = product,
        marketplace: Marketplace = Marketplace.BUILTBYBIT,
        suspended: Boolean = false,
    ) {
        val licenseId = newLicense(productId, license, suspended)
        runBlocking {
            fixture.database.transaction {
                MarketplacePurchaseTable.insert {
                    it[MarketplacePurchaseTable.marketplace] = marketplace.name
                    it[paymentRef] = "100-$buyer-$licenseId"
                    it[buyerRef] = buyer
                    it[MarketplacePurchaseTable.productId] = productId
                    it[MarketplacePurchaseTable.licenseId] = licenseId
                    it[MarketplacePurchaseTable.state] = state.name
                }
            }
        }
    }

    private fun proof(payment: String?, status: ReviewStatus, license: LicenseStatus = LicenseStatus.ACTIVE, productId: Long = product, suspended: Boolean = false) {
        val licenseId = newLicense(productId, license, suspended)
        runBlocking {
            fixture.database.transaction {
                VerificationReviewTable.insert {
                    it[userDiscordId] = ++holders + 1000
                    it[marketplace] = Marketplace.BUILTBYBIT.name
                    it[VerificationReviewTable.productId] = productId
                    it[paymentRef] = payment
                    it[proofName] = "proof.png"
                    it[proofType] = "image/png"
                    it[proofSize] = 100
                    it[proofUrl] = "https://cdn.discordapp.com/attachments/1/2/proof.png"
                    it[VerificationReviewTable.status] = status.name
                    it[VerificationReviewTable.licenseId] = licenseId
                }
            }
        }
    }

    private fun newLicense(productId: Long, status: LicenseStatus, suspended: Boolean): Long {
        val license = fixture.license(productId, ++holders, null)
        if (status != LicenseStatus.ACTIVE || suspended) {
            runBlocking {
                fixture.database.transaction {
                    LicenseTable.update({ LicenseTable.id eq license.id }) {
                        it[LicenseTable.status] = status.name
                        it[LicenseTable.staffSuspended] = suspended
                    }
                }
            }
        }
        return license.id
    }

    private fun verified(vararg reviewers: String, manual: Map<String, String> = emptyMap()): Set<String> =
        runBlocking { badges.verified(Marketplace.BUILTBYBIT, listing, reviewers.toList(), manual) }

    @Test
    fun `an active or expired purchase of the product earns the badge`() {
        purchase("1", PurchaseLinkStatus.ACTIVE)
        purchase("2", PurchaseLinkStatus.EXPIRED)

        assertEquals(setOf("1", "2"), verified("1", "2", "3"))
    }

    @Test
    fun `a refunded purchase or a revoked license takes the badge away`() {
        purchase("1", PurchaseLinkStatus.REFUNDED)
        purchase("2", PurchaseLinkStatus.ACTIVE, license = LicenseStatus.REVOKED)
        purchase("3", PurchaseLinkStatus.ACTIVE, license = LicenseStatus.REFUNDED)

        assertEquals(emptySet(), verified("1", "2", "3"))
    }

    @Test
    fun `a license that staff suspended gives no badge through a purchase or an approved proof`() {
        purchase("1", PurchaseLinkStatus.ACTIVE, suspended = true)
        purchase("2", PurchaseLinkStatus.ACTIVE)
        proof("100-3", ReviewStatus.APPROVED, suspended = true)
        proof("100-4", ReviewStatus.APPROVED)

        val badged = verified("1", "2", "3", "4", manual = mapOf("3" to "100-3", "4" to "100-4"))

        assertEquals(setOf("2", "4"), badged)
    }

    @Test
    fun `a purchase of another product or marketplace gives no badge`() {
        val other = fixture.product("other")
        purchase("1", PurchaseLinkStatus.ACTIVE, productId = other)
        purchase("2", PurchaseLinkStatus.ACTIVE, marketplace = Marketplace.SPIGOTMC)

        assertEquals(emptySet(), verified("1", "2"))
    }

    @Test
    fun `an approved proof of the reviewer's own payment earns the badge, a pending or denied one does not`() {
        proof("100-1", ReviewStatus.APPROVED)
        proof("100-2", ReviewStatus.PENDING)
        proof("100-3", ReviewStatus.DENIED)
        val manual = mapOf("1" to "100-1", "2" to "100-2", "3" to "100-3")

        assertEquals(setOf("1"), verified("1", "2", "3", manual = manual))
    }

    @Test
    fun `an approved proof counts only for its own reviewer, its product and an active license`() {
        val other = fixture.product("other")
        proof("100-1", ReviewStatus.APPROVED)
        proof("100-2", ReviewStatus.APPROVED, license = LicenseStatus.REVOKED)
        proof("100-3", ReviewStatus.APPROVED, productId = other)
        proof("100-9", ReviewStatus.APPROVED)

        val badged = verified("1", "2", "3", "4", manual = mapOf("1" to "100-1", "2" to "100-2", "3" to "100-3", "4" to "100-8"))

        assertEquals(setOf("1"), badged)
    }

    @Test
    fun `a reviewer with no payment mapping is not matched to a manual approval`() {
        proof("100-1", ReviewStatus.APPROVED)

        assertEquals(emptySet(), verified("1"))
    }

    @Test
    fun `more reviewers than one query chunk are all judged`() {
        val reviewers = (1..520).map { it.toString() }
        purchase("1", PurchaseLinkStatus.ACTIVE)
        purchase("519", PurchaseLinkStatus.ACTIVE)

        assertEquals(setOf("1", "519"), runBlocking { badges.verified(Marketplace.BUILTBYBIT, listing, reviewers, emptyMap()) })
    }
}
