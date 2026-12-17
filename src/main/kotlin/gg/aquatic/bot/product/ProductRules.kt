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
    const val MAX_BSTATS_ID = 9_999_999
    const val MAX_GITHUB_REPO = 100

    private const val SAME_ROLES = "The ping role must differ from the product role."

    private val SLUG = Regex("[a-z0-9][a-z0-9-]{0,${MAX_SLUG - 2}}[a-z0-9]")
    private val SUPPORTED_VERSIONS = Regex("[0-9][0-9.x ,+-]{0,${MAX_SUPPORTED_VERSIONS - 1}}")
    private val GITHUB_REPO = Regex("([A-Za-z0-9-]{1,39})/([A-Za-z0-9._-]{1,100})")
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

    fun bstatsId(id: Int): Validation<Int> =
        if (id in 1..MAX_BSTATS_ID) Validation.Valid(id) else Validation.Invalid("The bStats plugin id must be a number from 1 to $MAX_BSTATS_ID.")

    /** Accepts `owner/name` or the repository's github.com address; the result is lower-case, as GitHub ignores case. */
    fun githubRepo(raw: String): Validation<String> {
        val repo = raw.trim().removePrefix("https://github.com/").removePrefix("https://www.github.com/").removeSuffix("/").removeSuffix(".git")
        val match = GITHUB_REPO.matchEntire(repo)
        val valid = match != null && repo.length <= MAX_GITHUB_REPO && match.groupValues[2] != "." && match.groupValues[2] != ".."
        return if (valid) Validation.Valid(repo.lowercase()) else {
            Validation.Invalid("The GitHub repository must look like owner/name, or be the https://github.com/owner/name address.")
        }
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
        bstatsPluginId: Int? = null,
        githubRepo: String? = null,
        pingRoleId: Long? = null,
    ): Validation<ProductInput> {
        val checkedSlug = slug(slug).valueOr { return it }
        val checkedName = name(name).valueOr { return it }
        val role = discordRoleId?.let { snowflake(it, "role").valueOr { invalid -> return invalid } }
        val category = ticketCategoryId?.let { snowflake(it, "category").valueOr { invalid -> return invalid } }
        val source = versionSource?.let { versionSource(it).valueOr { invalid -> return invalid } }
        val versions = supportedVersions?.let { supportedVersions(it).valueOr { invalid -> return invalid } }
        val bstats = bstatsPluginId?.let { bstatsId(it).valueOr { invalid -> return invalid } }
        val repo = githubRepo?.let { githubRepo(it).valueOr { invalid -> return invalid } }
        val ping = pingRoleId?.let { snowflake(it, "ping role").valueOr { invalid -> return invalid } }
        if (ping != null && ping == role) return Validation.Invalid(SAME_ROLES)
        return Validation.Valid(ProductInput(checkedSlug, checkedName, role, category, source, versions, bstats, repo, ping))
    }

    fun patch(
        newSlug: String? = null,
        name: String? = null,
        discordRoleId: Change<Long> = Change.Keep,
        ticketCategoryId: Change<Long> = Change.Keep,
        versionSource: Change<String> = Change.Keep,
        supportedVersions: Change<String> = Change.Keep,
        bstatsPluginId: Change<Int> = Change.Keep,
        githubRepo: Change<String> = Change.Keep,
        pingRoleId: Change<Long> = Change.Keep,
    ): Validation<ProductPatch> {
        val slug = newSlug?.let { slug(it).valueOr { invalid -> return invalid } }
        val checkedName = name?.let { name(it).valueOr { invalid -> return invalid } }
        val role = checked(discordRoleId) { snowflake(it, "role") }.valueOr { return it }
        val category = checked(ticketCategoryId) { snowflake(it, "category") }.valueOr { return it }
        val source = checked(versionSource, ::versionSource).valueOr { return it }
        val versions = checked(supportedVersions, ::supportedVersions).valueOr { return it }
        val bstats = checked(bstatsPluginId, ::bstatsId).valueOr { return it }
        val repo = checked(githubRepo, ::githubRepo).valueOr { return it }
        val ping = checked(pingRoleId) { snowflake(it, "ping role") }.valueOr { return it }
        val newRole = (role as? Change.To)?.value
        if (newRole != null && newRole == (ping as? Change.To)?.value) return Validation.Invalid(SAME_ROLES)
        return Validation.Valid(ProductPatch(slug, checkedName, role, category, source, versions, bstats, repo, ping))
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
            marketplace == Marketplace.POLYMART && host in setOf("voxel.shop", "www.voxel.shop") ->
                if (voxelResource(url) == null) "Use a Voxel.shop resource or product URL." else null
            marketplace != null && host != marketplace.host && !host.endsWith(".${marketplace.host}") ->
                "$what must be on ${marketplace.host}."
            else -> null
        }
    }

    private val voxelListing = Regex(
        "https://(?:www[.])?(?:voxel[.]shop|polymart[.]org)(?::443)?/" +
            "(?:resource/(?:[a-z0-9_-]+[.])?([1-9][0-9]{0,9})|product/([1-9][0-9]{0,9})(?:/[a-z0-9_-]+)?)/?",
        RegexOption.IGNORE_CASE,
    )

    internal fun voxelResource(url: String): Long? {
        val match = voxelListing.matchEntire(url) ?: return null
        return (match.groups[1] ?: match.groups[2])?.value?.toLongOrNull()
    }
}
