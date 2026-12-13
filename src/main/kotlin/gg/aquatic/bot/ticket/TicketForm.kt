package gg.aquatic.bot.ticket

import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.product.Validation
import java.net.URI
import java.net.URISyntaxException

/** A validated opening form. [Invalid][Validation.Invalid] messages are written for the user who typed the values. */
data class TicketForm(
    val productId: Long,
    val mcVersion: String,
    val serverSoftware: String,
    val pluginVersion: String,
    val logLink: String?,
) {
    companion object {
        const val FIELD_PRODUCT = "product"
        const val FIELD_MC_VERSION = "mc_version"
        const val FIELD_SOFTWARE = "server_software"
        const val FIELD_PLUGIN_VERSION = "plugin_version"
        const val FIELD_LOG_LINK = "log_link"

        const val MAX_MC_VERSION = 16
        const val MAX_SOFTWARE = 32
        const val MAX_PLUGIN_VERSION = 32
        const val MAX_LOG_LINK = 200

        /** Discord lets a select menu hold 25 options; a longer catalogue falls back to typing the slug. */
        const val MAX_SELECT_OPTIONS = 25

        private val VERSION = Regex("[0-9A-Za-z.+_-]+")

        /** The products a ticket can be about, in the order they are offered. */
        fun choices(products: List<Product>): List<Product> =
            products.filter { it.status == ProductStatus.ACTIVE }.sortedBy { it.slug }

        /** [products] are the [choices] the modal offered; a value that names none of them is refused. */
        fun parse(raw: RawTicketForm, products: List<Product>): Validation<TicketForm> {
            val product = product(raw.product, products) ?: return invalid("Choose one of the listed products.")
            val mc = single(raw.mcVersion, MAX_MC_VERSION) ?: return invalid("The Minecraft version must be 1 to $MAX_MC_VERSION characters.")
            val software = single(raw.serverSoftware, MAX_SOFTWARE) ?: return invalid("The server software must be 1 to $MAX_SOFTWARE characters.")
            val version = raw.pluginVersion?.trim().orEmpty()
            if (version.isEmpty() || version.length > MAX_PLUGIN_VERSION || !VERSION.matches(version)) {
                return invalid("The plugin version must be 1 to $MAX_PLUGIN_VERSION letters, digits or . + _ -")
            }
            val link = raw.logLink?.trim().orEmpty()
            if (link.isNotEmpty() && !logLink(link)) {
                return invalid("The log link must be an https address of at most $MAX_LOG_LINK characters.")
            }
            return Validation.Valid(TicketForm(product.id, mc, software, version, link.ifEmpty { null }))
        }

        private fun product(value: String?, products: List<Product>): Product? {
            val key = value?.trim()?.lowercase().orEmpty()
            if (key.isEmpty()) return null
            val offered = choices(products)
            return if (offered.size <= MAX_SELECT_OPTIONS) offered.firstOrNull { it.id.toString() == key } else offered.firstOrNull { it.slug == key }
        }

        private fun single(value: String?, max: Int): String? {
            val text = value?.trim().orEmpty()
            return text.takeIf { it.isNotEmpty() && it.length <= max && text.none(Char::isISOControl) }
        }

        private fun logLink(link: String): Boolean {
            if (link.length > MAX_LOG_LINK || link.any { it.isWhitespace() || it.isISOControl() }) return false
            val uri = try {
                URI(link)
            } catch (_: URISyntaxException) {
                return false
            }
            return uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrEmpty() && uri.userInfo == null
        }

        private fun invalid(message: String): Validation.Invalid = Validation.Invalid(message)
    }
}
