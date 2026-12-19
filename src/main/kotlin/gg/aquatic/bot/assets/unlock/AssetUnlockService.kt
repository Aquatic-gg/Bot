package gg.aquatic.bot.assets.unlock

import gg.aquatic.bot.assets.AssetPolicy
import gg.aquatic.bot.assets.AssetStore
import gg.aquatic.bot.assets.grant.AssetGrants
import gg.aquatic.bot.assets.grant.GrantResult
import gg.aquatic.bot.command.MemberCooldown
import gg.aquatic.bot.http.RateLimiter
import gg.aquatic.bot.license.LicenseTable
import gg.aquatic.bot.marketplace.ListingRefs
import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.marketplace.store.MarketplacePurchaseTable
import gg.aquatic.bot.marketplace.store.PurchaseLinkStatus
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.product.Marketplace
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.slf4j.LoggerFactory
import java.time.Clock
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.max

/**
 * Unlocks a review-locked asset when BuiltByBit confirms a review by one of the member's own linked purchases of the
 * product. [lookup] is null while no BuiltByBit token is configured. The marketplace is asked outside any transaction, and
 * anything but a complete answer grants nothing. Checks are limited to one per member per [COOLDOWN_MILLIS] and
 * [CHECKS_PER_MINUTE] overall; the member's linked purchases are read before a check is counted, so a member who has not
 * linked one loses no cooldown. A check that asked the marketplace is kept as the member's last check (time and outcome
 * only); failing to keep it never changes the answer.
 */
class AssetUnlockService(
    private val database: Database,
    private val assets: AssetStore,
    private val grants: AssetGrants,
    private val checks: ReviewCheckStore,
    private val lookup: ReviewLookup?,
    private val listings: ListingRefs,
    private val clock: Clock = Clock.systemUTC(),
    private val cooldown: MemberCooldown = MemberCooldown(COOLDOWN_MILLIS, clock::millis),
    private val overall: RateLimiter = RateLimiter(clock, CHECKS_PER_MINUTE, CHECKS_PER_MINUTE),
) {
    private val logger = LoggerFactory.getLogger(AssetUnlockService::class.java)

    suspend fun check(memberDiscordId: Long, assetId: Long): UnlockResult {
        val candidate = assets.candidate(memberDiscordId, assetId) ?: return UnlockResult.NoAccess
        val marketplace = when (val decision = candidate.decision(clock.instant())) {
            AssetPolicy.Decision.Hidden -> return UnlockResult.NoAccess
            AssetPolicy.Decision.Downloadable -> return UnlockResult.AlreadyOpen
            is AssetPolicy.Decision.Locked -> decision.marketplace
        }
        val lookup = lookup
        if (marketplace != Marketplace.BUILTBYBIT || lookup == null) return UnlockResult.ManualOnly(marketplace)

        val productId = candidate.asset.productId
        val buyerRefs = buyerRefs(memberDiscordId, productId)
        if (buyerRefs.isEmpty()) return UnlockResult.NotLinked
        val resources = listings.of(Marketplace.BUILTBYBIT)
            .filter { it.productId == productId }
            .mapNotNull { ref -> ref.externalId.toLongOrNull()?.takeIf { it > 0 } }
            .distinct()
            .take(MAX_RESOURCES)
        if (resources.isEmpty()) return UnlockResult.ManualOnly(marketplace)

        val wait = cooldown.admit(memberDiscordId)
        if (wait > 0) return UnlockResult.Cooldown(max(1, (wait + 999) / 1000))
        if (!overall.allow(OVERALL_KEY)) return UnlockResult.Busy

        var failed = false
        var found = false
        for (resource in resources) {
            when (val result = lookup.hasReview(resource, buyerRefs)) {
                is ProviderResult.Ok -> if (result.value) {
                    found = true
                    break
                }
                is ProviderResult.Failed, is ProviderResult.RateLimited, ProviderResult.InvalidClaim -> failed = true
            }
        }
        val result = when {
            !found -> if (failed) UnlockResult.Unavailable else UnlockResult.NotFound
            else -> when (grants.grantFromReview(memberDiscordId, productId, marketplace)) {
                is GrantResult.Granted, GrantResult.AlreadyGranted -> UnlockResult.Unlocked
                GrantResult.AssetMismatch, GrantResult.ProductMissing -> {
                    logger.warn("Asset {} could not be unlocked: its product {} is gone", assetId, productId)
                    UnlockResult.Unavailable
                }
            }
        }
        val outcome = when (result) {
            UnlockResult.Unlocked -> ReviewCheckOutcome.GRANTED
            UnlockResult.NotFound -> ReviewCheckOutcome.NOT_REVIEWED
            else -> ReviewCheckOutcome.LOOKUP_UNAVAILABLE
        }
        remember(memberDiscordId, assetId, productId, marketplace, outcome)
        return result
    }

    /**
     * Records the last check; a failure is logged and never changes the answer. A check still in flight when the member's
     * erasure is confirmed may record a row after it (the same residual risk as a grant made from a review).
     */
    private suspend fun remember(
        memberDiscordId: Long,
        assetId: Long,
        productId: Long,
        marketplace: Marketplace,
        outcome: ReviewCheckOutcome,
    ) {
        try {
            checks.record(memberDiscordId, productId, marketplace, outcome, clock.instant())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Review check of asset {} product {} not recorded", assetId, productId, e)
        }
    }

    private suspend fun buyerRefs(memberDiscordId: Long, productId: Long): Set<String> = database.transaction {
        (MarketplacePurchaseTable innerJoin LicenseTable).selectAll()
            .where {
                (MarketplacePurchaseTable.marketplace eq Marketplace.BUILTBYBIT.name) and
                    (MarketplacePurchaseTable.productId eq productId) and
                    (LicenseTable.holderDiscordId eq memberDiscordId) and
                    (MarketplacePurchaseTable.state inList PURCHASE_STATES)
            }
            .mapTo(HashSet()) { it[MarketplacePurchaseTable.buyerRef] }
    }

    companion object {
        const val COOLDOWN_MILLIS = 5 * 60_000L
        const val CHECKS_PER_MINUTE = 20
        private const val MAX_RESOURCES = 5
        private const val OVERALL_KEY = "builtbybit"
        private val PURCHASE_STATES = listOf(PurchaseLinkStatus.ACTIVE.name, PurchaseLinkStatus.EXPIRED.name)
    }
}
