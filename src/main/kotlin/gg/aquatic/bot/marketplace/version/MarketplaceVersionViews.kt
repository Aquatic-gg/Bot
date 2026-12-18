package gg.aquatic.bot.marketplace.version

import gg.aquatic.bot.marketplace.ListingResources
import gg.aquatic.bot.product.MarketplaceVersionSource
import gg.aquatic.bot.product.MarketplaceVersionView
import gg.aquatic.bot.product.Product
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Duration

/**
 * Joins the stored versions to the listings they were read for. A stored value shows only while its resource is the one the
 * listing names now, and a failing store gives no versions rather than a failing catalog.
 */
class MarketplaceVersionViews(
    private val records: VersionRecords,
    private val staleAfter: Duration,
    private val clock: Clock = Clock.systemUTC(),
) : MarketplaceVersionSource {
    private val logger = LoggerFactory.getLogger(MarketplaceVersionViews::class.java)

    override suspend fun of(products: List<Product>): Map<Long, List<MarketplaceVersionView>> {
        val stored = try {
            records.all()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger.warn("The stored marketplace versions could not be read, the catalog is served without them", failure)
            return emptyMap()
        }.associateBy { it.productId to it.marketplace }
        val staleBefore = clock.instant().minus(staleAfter)
        return products.associate { product ->
            product.id to product.listings.mapNotNull { listing ->
                val row = stored[product.id to listing.marketplace] ?: return@mapNotNull null
                val checkedAt = row.checkedAt ?: return@mapNotNull null
                val version = row.version ?: return@mapNotNull null
                if (row.resourceId != ListingResources.idOf(listing)) return@mapNotNull null
                MarketplaceVersionView(listing.marketplace, version, row.releasedAt, listing.url, checkedAt, checkedAt.isBefore(staleBefore))
            }
        }
    }

    companion object {
        private const val MISSED_POLLS = 3L

        /** A version counts as stale after three missed polls; the poll interval is the only configured age. */
        fun staleAfter(pollMinutes: Int): Duration = Duration.ofMinutes(MISSED_POLLS * pollMinutes)
    }
}
