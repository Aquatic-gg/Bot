package gg.aquatic.bot.marketplace

import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductRules
import gg.aquatic.bot.stats.source.SourceRef
import gg.aquatic.bot.stats.source.SourceRefs
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap

/**
 * The listings of a marketplace as the provider addresses them: the resource id read from each listing's page address.
 * A listing whose address names no resource is skipped and logged once, so a staff typo never stops the others.
 */
class ListingRefs(private val products: suspend () -> List<Product>) {
    private val logger = LoggerFactory.getLogger(ListingRefs::class.java)
    private val reported: MutableSet<Pair<Long, Marketplace>> = ConcurrentHashMap.newKeySet()

    suspend fun of(marketplace: Marketplace): List<ListingRef> = products().flatMap { product ->
        product.listings.filter { it.marketplace == marketplace }.mapNotNull { listing ->
            val id = when (marketplace) {
                Marketplace.BUILTBYBIT -> (SourceRefs.parse(listing.url) as? SourceRef.BuiltByBit)?.resourceId
                Marketplace.POLYMART -> ProductRules.voxelResource(listing.url)
                else -> null
            }
            if (id == null && reported.size < MAX_REPORTED && reported.add(product.id to marketplace)) {
                logger.warn("Product {} has a {} listing whose address names no resource, it cannot be verified against", product.slug, marketplace)
            }
            id?.let { ListingRef(product.id, it.toString()) }
        }
    }

    private companion object {
        const val MAX_REPORTED = 1000
    }
}
