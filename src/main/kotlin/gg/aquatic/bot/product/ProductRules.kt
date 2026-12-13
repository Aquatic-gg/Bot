package gg.aquatic.bot.product

import java.math.BigDecimal
import java.net.URI
import java.net.URISyntaxException

/** Validation of everything staff type about a product. Input is trimmed; the first problem found is reported. */
object ProductRules {
    const val MAX_SLUG = 32
    const val MAX_NAME = 100
    const val MAX_URL = 300
    const val MAX_SUPPORTED_VERSIONS = 100
    const val MAX_PRICE = 10_000

    private val SLUG = Regex("[a-z0-9][a-z0-9-]{0,${MAX_SLUG - 2}}[a-z0-9]")
    private val SUPPORTED_VERSIONS = Regex("[0-9][0-9.x ,+-]{0,${MAX_SUPPORTED_VERSIONS - 1}}")
    private val PRICE = Regex("[0-9]{1,5}(\\.[0-9]{1,2})?")

    fun slug(raw: String): Validation<String> {
        val slug = raw.trim()
        return if (SLUG.matches(slug)) Validation.Valid(slug) else {
            Validation.Invalid("The slug must be 2 to $MAX_SLUG characters: lower-case letters, digits and dashes, not starting or ending with a dash.")
        }
    }

    fun name(raw: String): Validation<String> {
        val name = raw.trim()
        val length = name.codePointCount(0, name.length)
        return when {
            length == 0 || length > MAX_NAME -> Validation.Invalid("The name must be 1 to $MAX_NAME characters.")
            name.any(Character::isISOControl) -> Validation.Invalid("The name must be one line without control characters.")
            else -> Validation.Valid(name)
        }
    }

    fun snowflake(id: Long, what: String): Validation<Long> =
        if (id > 0) Validation.Valid(id) else Validation.Invalid("The $what is not a valid Discord id.")

    fun versionSource(raw: String): Validation<String> {
        val url = raw.trim()
        return httpsUrl(url, "The version source")?.let { Validation.Invalid(it) } ?: Validation.Valid(url)
    }

    fun supportedVersions(raw: String): Validation<String> {
        val versions = raw.trim()
        return if (SUPPORTED_VERSIONS.matches(versions)) Validation.Valid(versions) else {
            Validation.Invalid("Supported versions must be up to $MAX_SUPPORTED_VERSIONS characters of digits, dots, x, commas, plus, dash and spaces, such as 1.20-1.21.x.")
        }
    }

    fun input(
        slug: String,
        name: String,
        discordRoleId: Long?,
        ticketCategoryId: Long?,
        versionSource: String?,
        supportedVersions: String?,
    ): Validation<ProductInput> {
        val checkedSlug = slug(slug).valueOr { return it }
        val checkedName = name(name).valueOr { return it }
        val role = discordRoleId?.let { snowflake(it, "role").valueOr { invalid -> return invalid } }
        val category = ticketCategoryId?.let { snowflake(it, "category").valueOr { invalid -> return invalid } }
        val source = versionSource?.let { versionSource(it).valueOr { invalid -> return invalid } }
        val versions = supportedVersions?.let { supportedVersions(it).valueOr { invalid -> return invalid } }
        return Validation.Valid(ProductInput(checkedSlug, checkedName, role, category, source, versions))
    }

    fun patch(
        newSlug: String? = null,
        name: String? = null,
        discordRoleId: Change<Long> = Change.Keep,
        ticketCategoryId: Change<Long> = Change.Keep,
        versionSource: Change<String> = Change.Keep,
        supportedVersions: Change<String> = Change.Keep,
    ): Validation<ProductPatch> {
        val slug = newSlug?.let { slug(it).valueOr { invalid -> return invalid } }
        val checkedName = name?.let { name(it).valueOr { invalid -> return invalid } }
        val role = checked(discordRoleId) { snowflake(it, "role") }.valueOr { return it }
        val category = checked(ticketCategoryId) { snowflake(it, "category") }.valueOr { return it }
        val source = checked(versionSource, ::versionSource).valueOr { return it }
        val versions = checked(supportedVersions, ::supportedVersions).valueOr { return it }
        return Validation.Valid(ProductPatch(slug, checkedName, role, category, source, versions))
    }

    /** [price] is a decimal with at most two places, 0 to 10000, such as `9.99`. */
    fun listing(marketplace: Marketplace, url: String, price: String, currency: String): Validation<ListingInput> {
        val checkedUrl = listingUrl(marketplace, url).valueOr { return it }
        val priceMinor = price(price).valueOr { return it }
        val listingCurrency = currency(currency).valueOr { return it }
        return Validation.Valid(ListingInput(Listing(marketplace, checkedUrl, priceMinor, listingCurrency)))
    }

    fun listingUrl(marketplace: Marketplace, raw: String): Validation<String> {
        val url = raw.trim()
        return httpsUrl(url, "The listing URL", marketplace)?.let { Validation.Invalid(it) } ?: Validation.Valid(url)
    }

    /** Gives the price in minor units. */
    fun price(raw: String): Validation<Int> {
        val trimmed = raw.trim()
        val invalid = Validation.Invalid("The price must be a number from 0 to $MAX_PRICE with at most two decimals, such as 9.99.")
        if (!PRICE.matches(trimmed)) return invalid
        val price = BigDecimal(trimmed)
        return if (price > BigDecimal(MAX_PRICE)) invalid else Validation.Valid(price.movePointRight(2).toInt())
    }

    fun currency(raw: String): Validation<ListingCurrency> {
        val currency = ListingCurrency.entries.firstOrNull { it.name == raw.trim().uppercase() }
        return if (currency != null) Validation.Valid(currency) else {
            Validation.Invalid("The currency must be one of ${ListingCurrency.entries.joinToString(", ")}.")
        }
    }

    private fun <T> checked(change: Change<T>, check: (T) -> Validation<T>): Validation<Change<T>> = when (change) {
        Change.Keep -> Validation.Valid(Change.Keep)
        is Change.To -> change.value?.let { value ->
            when (val result = check(value)) {
                is Validation.Valid -> Validation.Valid(Change.To(result.value))
                is Validation.Invalid -> result
            }
        } ?: Validation.Valid(Change.To<T>(null))
    }

    /** Returns the problem, or null when [url] is https, short, free of credentials and (when given) on the marketplace's host. */
    private fun httpsUrl(url: String, what: String, marketplace: Marketplace? = null): String? {
        val uri = try {
            URI(url)
        } catch (_: URISyntaxException) {
            return "$what is not a valid URL."
        }
        val host = uri.host?.lowercase()
        return when {
            url.length > MAX_URL -> "$what must be at most $MAX_URL characters."
            uri.scheme?.lowercase() != "https" || host.isNullOrEmpty() -> "$what must be an https URL."
            uri.userInfo != null -> "$what must not contain credentials."
            uri.port != -1 && uri.port != 443 -> "$what must use the default https port."
            marketplace != null && host != marketplace.host && !host.endsWith(".${marketplace.host}") ->
                "$what must be on ${marketplace.host}."
            else -> null
        }
    }
}
