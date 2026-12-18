package gg.aquatic.bot.marketplace

import gg.aquatic.bot.product.Listing
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.ProductRules
import gg.aquatic.bot.stats.source.SourceRef
import gg.aquatic.bot.stats.source.SourceRefs

/** The marketplace's own resource id of a listing, read from its page address; null when the address names none. */
object ListingResources {
    fun idOf(listing: Listing): String? = when (listing.marketplace) {
        Marketplace.BUILTBYBIT -> (SourceRefs.parse(listing.url) as? SourceRef.BuiltByBit)?.resourceId?.toString()
        Marketplace.POLYMART -> ProductRules.voxelResource(listing.url)?.toString()
        else -> null
    }
}
