package gg.aquatic.bot.marketplace.voxel

import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductRules
import gg.aquatic.bot.product.ProductStatus

internal class VoxelListing(val product: Product, val ref: ListingRef) {
    companion object {
        fun active(products: List<Product>): List<VoxelListing> {
            val mapped = products.mapNotNull { product ->
                val listing = product.listings.singleOrNull { it.marketplace == Marketplace.POLYMART } ?: return@mapNotNull null
                val id = ProductRules.voxelResource(listing.url) ?: return@mapNotNull null
                VoxelListing(product, ListingRef(product.id, id.toString()))
            }
            val counts = mapped.groupingBy { it.ref.externalId }.eachCount()
            return mapped.filter { it.product.status == ProductStatus.ACTIVE && counts[it.ref.externalId] == 1 }
        }
    }
}
