package gg.aquatic.bot.showcase

import gg.aquatic.bot.product.Listing
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.stats.DisplayVersion
import gg.aquatic.bot.stats.ProductStats
import gg.aquatic.bot.text.LineCut
import java.util.Locale

/**
 * Turns a product and its stored numbers into the card shown in the channel. A part that has no value is left out, never
 * shown as a blank or a zero; the limits are Discord's, so a card never fails to send over its length.
 */
class ShowcaseRenderer {
    fun render(product: Product, stats: ProductStats?): ShowcaseCard {
        val fields = listOfNotNull(
            DisplayVersion.of(stats)?.let { ShowcaseField("Version", cut(it, MAX_VALUE)) },
            minecraft(product, stats)?.let { ShowcaseField("Minecraft", cut(it, MAX_VALUE)) },
            rating(stats)?.let { ShowcaseField("Rating", it) },
            usage(stats)?.let { ShowcaseField("Usage", it) },
        )
        return ShowcaseCard(cut(product.name, MAX_TITLE), fields, buttons(product.listings))
    }

    /** The message that carries the button opening the release ping menu; [openId] is the button's custom id. */
    fun pingMenu(openId: String): ShowcaseCard = ShowcaseCard(
        "Release pings",
        listOf(ShowcaseField("Get notified", "Choose which products ping you when a new version is released. You can change it any time, or use /releases.")),
        action = ShowcaseAction("Choose release pings", openId),
    )

    private fun minecraft(product: Product, stats: ProductStats?): String? {
        product.supportedVersions?.let { return it }
        val versions = stats?.market?.mcVersions.orEmpty()
        return when {
            versions.isEmpty() -> null
            versions.size <= MAX_LISTED_VERSIONS -> versions.joinToString(", ")
            else -> "${versions.first()}-${versions.last()}"
        }
    }

    private fun rating(stats: ProductStats?): String? {
        val market = stats?.market ?: return null
        val score = market.rating?.let { String.format(Locale.US, "%.1f/5", it) }
        val reviews = market.reviews?.let { "${count(it)} ${if (it == 1) "review" else "reviews"}" }
        return when {
            score != null && reviews != null -> "$score ($reviews)"
            else -> score ?: reviews
        }
    }

    private fun usage(stats: ProductStats?): String? {
        val servers = stats?.servers?.servers?.let { "${count(it)} ${if (it == 1) "server" else "servers"}" }
        val players = stats?.servers?.players?.let { "${count(it)} ${if (it == 1) "player" else "players"}" }
        return listOfNotNull(servers, players).joinToString(" / ").ifEmpty { null }
    }

    private fun buttons(listings: List<Listing>): List<ShowcaseButton> =
        listings
            .filter { it.url.startsWith("https://") && it.url.length <= MAX_URL }
            .take(MAX_BUTTONS)
            .map { ShowcaseButton(cut("${label(it.marketplace)} - ${price(it)}", MAX_LABEL), it.url) }

    private fun label(marketplace: Marketplace) = when (marketplace) {
        Marketplace.BUILTBYBIT -> "BuiltByBit"
        Marketplace.SPIGOTMC -> "SpigotMC"
        Marketplace.POLYMART -> "Polymart"
    }

    private fun price(listing: Listing): String =
        if (listing.priceMinor == 0) "Free" else String.format(Locale.US, "%d.%02d %s", listing.priceMinor / 100, listing.priceMinor % 100, listing.currency.name)

    private fun count(value: Int) = String.format(Locale.US, "%,d", value)

    private fun cut(text: String, max: Int) = LineCut.cut(text, max)

    private companion object {
        const val MAX_TITLE = 256
        const val MAX_VALUE = 1024
        const val MAX_LABEL = 80
        const val MAX_URL = 512
        const val MAX_BUTTONS = 5
        const val MAX_LISTED_VERSIONS = 6
    }
}
