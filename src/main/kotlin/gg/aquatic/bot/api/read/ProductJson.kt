package gg.aquatic.bot.api.read

import gg.aquatic.bot.product.Listing
import gg.aquatic.bot.product.MarketplaceVersionView
import gg.aquatic.bot.product.ProductView
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The wire shape of a product. It is built from [ProductView] only, so nothing outside the public read model can appear. */
object ProductJson {
    fun product(view: ProductView): JsonObject = JsonObject(
        linkedMapOf(
            "slug" to JsonPrimitive(view.slug),
            "name" to JsonPrimitive(view.name),
            "versions" to JsonObject(
                linkedMapOf(
                    "supported" to nullable(view.supportedVersions),
                    "source" to nullable(view.versionSource),
                ),
            ),
            "listings" to JsonArray(view.listings.sortedBy { key(it) }.map(::listing)),
            "marketplaceVersions" to JsonArray(view.marketplaceVersions.sortedBy { it.marketplace.name }.map(::marketplaceVersion)),
        ),
    )

    private fun marketplaceVersion(version: MarketplaceVersionView): JsonObject = JsonObject(
        linkedMapOf(
            "marketplace" to JsonPrimitive(version.marketplace.name.lowercase()),
            "version" to JsonPrimitive(version.version),
            "releasedAt" to (version.releasedAt?.let { JsonPrimitive(it.toString()) } ?: JsonNull),
            "url" to JsonPrimitive(version.url),
            "checkedAt" to JsonPrimitive(version.checkedAt.toString()),
            "stale" to JsonPrimitive(version.stale),
        ),
    )

    fun catalog(views: List<ProductView>): JsonObject =
        JsonObject(mapOf("products" to JsonArray(views.sortedBy { it.slug }.map(::product))))

    private fun listing(listing: Listing): JsonObject = JsonObject(
        linkedMapOf(
            "marketplace" to JsonPrimitive(key(listing)),
            "url" to JsonPrimitive(listing.url),
            "price" to JsonObject(
                linkedMapOf(
                    "amountMinor" to JsonPrimitive(listing.priceMinor),
                    "currency" to JsonPrimitive(listing.currency.name),
                ),
            ),
        ),
    )

    private fun key(listing: Listing) = listing.marketplace.name.lowercase()

    private fun nullable(value: String?) = if (value == null) JsonNull else JsonPrimitive(value)
}
