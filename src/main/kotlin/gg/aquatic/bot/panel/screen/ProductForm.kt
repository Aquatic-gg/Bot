package gg.aquatic.bot.panel.screen

import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.product.Change
import gg.aquatic.bot.product.ListingInput
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.ProductInput
import gg.aquatic.bot.product.ProductPatch
import gg.aquatic.bot.product.ProductRules
import gg.aquatic.bot.product.Validation

/**
 * Turns the fields of a product form into the values the product service takes, reporting every bad field at once.
 * Role and category stay with `/product`; the panel edits the registry fields only.
 */
object ProductForm {
    const val SLUG = "slug"
    const val NEW_SLUG = "new_slug"
    const val NAME = "name"
    const val VERSION_SOURCE = "version_source"
    const val SUPPORTED_VERSIONS = "supported_versions"
    const val REASON = "reason"
    const val MARKETPLACE = "marketplace"
    const val URL = "url"
    const val PRICE = "price"
    const val CURRENCY = "currency"
    const val CLEAR_PREFIX = "clear_"
    const val CLEAR_VERSION_SOURCE = CLEAR_PREFIX + VERSION_SOURCE
    const val CLEAR_SUPPORTED_VERSIONS = CLEAR_PREFIX + SUPPORTED_VERSIONS

    /** The key of an error that belongs to no single field. */
    const val FORM = "_form"

    val CREATE_FIELDS = setOf(SLUG, NAME, VERSION_SOURCE, SUPPORTED_VERSIONS, REASON)
    val EDIT_FIELDS = setOf(NEW_SLUG, NAME, VERSION_SOURCE, SUPPORTED_VERSIONS, CLEAR_VERSION_SOURCE, CLEAR_SUPPORTED_VERSIONS, REASON)
    val LISTING_FIELDS = setOf(MARKETPLACE, URL, PRICE, CURRENCY, REASON)
    val REASON_FIELDS = setOf(REASON)

    sealed interface Result<out T> {
        data class Valid<T>(val value: T, val reason: Reason) : Result<T>

        /** Messages by field name; safe to show to the staff member who typed the values. */
        data class Invalid(val errors: Map<String, String>) : Result<Nothing>
    }

    fun create(fields: Map<String, String>): Result<ProductInput> {
        val errors = LinkedHashMap<String, String>()
        val slug = check(errors, SLUG, ProductRules.slug(fields.text(SLUG)))
        val name = check(errors, NAME, ProductRules.name(fields.text(NAME)))
        val source = fields.text(VERSION_SOURCE).takeIf { it.isNotEmpty() }
            ?.let { check(errors, VERSION_SOURCE, ProductRules.versionSource(it)) }
        val versions = fields.text(SUPPORTED_VERSIONS).takeIf { it.isNotEmpty() }
            ?.let { check(errors, SUPPORTED_VERSIONS, ProductRules.supportedVersions(it)) }
        val reason = reason(errors, fields)
        if (errors.isNotEmpty() || slug == null || name == null || reason == null) return Result.Invalid(errors)
        return when (val input = ProductRules.input(slug, name, null, null, source, versions)) {
            is Validation.Valid -> Result.Valid(input.value, reason)
            is Validation.Invalid -> Result.Invalid(mapOf(FORM to input.message))
        }
    }

    /** An empty optional field keeps its value, unless its `clear_` box is ticked: then it is emptied, as `/product edit clear` does. */
    fun edit(fields: Map<String, String>): Result<ProductPatch> {
        val errors = LinkedHashMap<String, String>()
        val newSlug = fields.text(NEW_SLUG).takeIf { it.isNotEmpty() }?.let { check(errors, NEW_SLUG, ProductRules.slug(it)) }
        val name = fields.text(NAME).takeIf { it.isNotEmpty() }?.let { check(errors, NAME, ProductRules.name(it)) }
        val source = change(errors, fields, VERSION_SOURCE, ProductRules::versionSource)
        val versions = change(errors, fields, SUPPORTED_VERSIONS, ProductRules::supportedVersions)
        val reason = reason(errors, fields)
        if (errors.isNotEmpty() || reason == null) return Result.Invalid(errors)
        return when (val patch = ProductRules.patch(newSlug, name, versionSource = source, supportedVersions = versions)) {
            is Validation.Valid -> Result.Valid(patch.value, reason)
            is Validation.Invalid -> Result.Invalid(mapOf(FORM to patch.message))
        }
    }

    /** [marketplace] comes from the path, not the form. */
    fun listing(marketplace: Marketplace, fields: Map<String, String>): Result<ListingInput> {
        val errors = LinkedHashMap<String, String>()
        check(errors, URL, ProductRules.listingUrl(marketplace, fields.text(URL)))
        check(errors, PRICE, ProductRules.price(fields.text(PRICE)))
        check(errors, CURRENCY, ProductRules.currency(fields.text(CURRENCY)))
        val reason = reason(errors, fields)
        if (errors.isNotEmpty() || reason == null) return Result.Invalid(errors)
        return when (val input = ProductRules.listing(marketplace, fields.text(URL), fields.text(PRICE), fields.text(CURRENCY))) {
            is Validation.Valid -> Result.Valid(input.value, reason)
            is Validation.Invalid -> Result.Invalid(mapOf(FORM to input.message))
        }
    }

    /** The marketplace named by a form or path value, matched exactly. */
    fun marketplace(raw: String): Marketplace? = Marketplace.entries.firstOrNull { it.name == raw }

    /** A form that carries only a reason: archive and listing removal. */
    fun reasonOnly(fields: Map<String, String>): Result<Unit> {
        val errors = LinkedHashMap<String, String>()
        val reason = reason(errors, fields)
        return if (reason == null) Result.Invalid(errors) else Result.Valid(Unit, reason)
    }

    private fun change(
        errors: MutableMap<String, String>,
        fields: Map<String, String>,
        field: String,
        rule: (String) -> Validation<String>,
    ): Change<String> {
        val value = fields.text(field)
        val clear = fields.containsKey(CLEAR_PREFIX + field)
        return when {
            value.isNotEmpty() && clear -> {
                errors[field] = "Give a value or tick clear, not both."
                Change.Keep
            }
            clear -> Change.To(null)
            value.isEmpty() -> Change.Keep
            else -> check(errors, field, rule(value))?.let { Change.To(it) } ?: Change.Keep
        }
    }

    private fun reason(errors: MutableMap<String, String>, fields: Map<String, String>): Reason? =
        Reason.parse(fields.text(REASON)).also { if (it == null) errors[REASON] = "The reason must be 3 to ${Reason.MAX_LENGTH} characters." }

    private fun <T> check(errors: MutableMap<String, String>, field: String, validation: Validation<T>): T? = when (validation) {
        is Validation.Valid -> validation.value
        is Validation.Invalid -> {
            errors[field] = validation.message
            null
        }
    }

    private fun Map<String, String>.text(field: String): String = this[field].orEmpty().trim()
}
