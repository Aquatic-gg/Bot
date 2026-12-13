package gg.aquatic.bot.panel.screen

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.panel.NavEntry
import gg.aquatic.bot.panel.PanelRouting
import gg.aquatic.bot.panel.PanelScreen
import gg.aquatic.bot.panel.StaffCall
import gg.aquatic.bot.panel.auth.Permission
import gg.aquatic.bot.panel.web.FormBody
import gg.aquatic.bot.product.ListingCurrency
import gg.aquatic.bot.product.ListingInput
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.product.ProductError
import gg.aquatic.bot.product.ProductResult
import gg.aquatic.bot.product.ProductRules
import gg.aquatic.bot.product.ProductService
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.product.Validation
import io.ktor.http.HttpStatusCode
import io.ktor.server.html.respondHtmlFragment
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import kotlinx.html.ButtonType
import kotlinx.html.CommonAttributeGroupFacade
import kotlinx.html.FlowContent
import kotlinx.html.FormMethod
import kotlinx.html.InputType
import kotlinx.html.TBODY
import kotlinx.html.a
import kotlinx.html.button
import kotlinx.html.div
import kotlinx.html.form
import kotlinx.html.h2
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.option
import kotlinx.html.p
import kotlinx.html.select
import kotlinx.html.table
import kotlinx.html.tbody
import kotlinx.html.td
import kotlinx.html.th
import kotlinx.html.thead
import kotlinx.html.tr

/**
 * Products for staff holding `products.manage`: list, create, edit, archive and listings. Writes go through the same
 * [ProductService] as `/product` and the signed API, so they leave the same `product.*` audit entries and wake the same
 * change listener. Role and category are not editable here; they need the role guard of `/product`.
 */
class ProductsScreen(private val service: ProductService, private val catalog: ProductCatalog) : PanelScreen {
    override val navigation = listOf(NavEntry("Products", "/panel/products", Permission.PRODUCTS_MANAGE))

    override fun PanelRouting.install() {
        page("/products", Permission.PRODUCTS_MANAGE) {
            val products = catalog.adminList()
            respondPage("Products") {
                productTable(products)
                h2 { +"New product" }
                createForm(FormState.EMPTY)
            }
        }
        page("/products/{slug}", Permission.PRODUCTS_MANAGE) {
            val product = pathSlug()?.let { catalog.admin(it) }
            if (product == null) notFound() else respondPage(product.name) { detail(product) }
        }
        action("/products", Permission.PRODUCTS_MANAGE) {
            val fields = read(ProductForm.CREATE_FIELDS) { createForm(it) } ?: return@action
            conclude(ProductForm.create(fields), fields, ProductForm.SLUG, { createForm(it) }) { actor, reason, input ->
                service.create(actor, reason, input)
            }
        }
        action("/products/{slug}/edit", Permission.PRODUCTS_MANAGE) {
            val slug = pathSlug() ?: return@action notFound()
            val fields = read(ProductForm.EDIT_FIELDS) { editForm(slug, it) } ?: return@action
            conclude(ProductForm.edit(fields), fields, ProductForm.NEW_SLUG, { editForm(slug, it) }) { actor, reason, patch ->
                service.update(actor, reason, slug, patch)
            }
        }
        action("/products/{slug}/archive", Permission.PRODUCTS_MANAGE) {
            val slug = pathSlug() ?: return@action notFound()
            val fields = read(ProductForm.REASON_FIELDS) { archiveForm(slug, it) } ?: return@action
            conclude(ProductForm.reasonOnly(fields), fields, ProductForm.FORM, { archiveForm(slug, it) }) { actor, reason, _ ->
                service.archive(actor, reason, slug)
            }
        }
        action("/products/{slug}/listings", Permission.PRODUCTS_MANAGE) {
            val slug = pathSlug() ?: return@action notFound()
            val fields = read(ProductForm.LISTING_FIELDS) { listingForm(slug, it) } ?: return@action
            val marketplace = ProductForm.marketplace(fields[ProductForm.MARKETPLACE].orEmpty())
            val parsed = ProductForm.listing(marketplace ?: Marketplace.entries.first(), fields)
            val checked = if (marketplace == null) markUnknownMarketplace(parsed) else parsed
            conclude(checked, fields, ProductForm.FORM, { listingForm(slug, it) }) { actor, reason, input ->
                service.setListing(actor, reason, slug, input)
            }
        }
        action("/products/{slug}/listings/{marketplace}/remove", Permission.PRODUCTS_MANAGE) {
            val slug = pathSlug() ?: return@action notFound()
            val marketplace = call.parameters["marketplace"]?.let(ProductForm::marketplace) ?: return@action notFound()
            val fields = read(ProductForm.REASON_FIELDS) { removeForm(slug, marketplace, it) } ?: return@action
            conclude(ProductForm.reasonOnly(fields), fields, ProductForm.FORM, { removeForm(slug, marketplace, it) }) { actor, reason, _ ->
                service.removeListing(actor, reason, slug, marketplace)
            }
        }
    }

    /** The marketplace is a form field, so a value that names none is a field error; the url rule then has no host to check. */
    private fun markUnknownMarketplace(parsed: ProductForm.Result<ListingInput>): ProductForm.Result<ListingInput> {
        val others = (parsed as? ProductForm.Result.Invalid)?.errors.orEmpty() - ProductForm.URL
        return ProductForm.Result.Invalid(mapOf(ProductForm.MARKETPLACE to "Choose a marketplace.") + others)
    }

    /** A body that cannot be read answers like any other refusal, because the panel's htmx swaps only a 422. */
    private suspend fun StaffCall.read(names: Set<String>, form: FlowContent.(FormState) -> Unit): Map<String, String>? =
        when (val parsed = FormBody.read(call, names)) {
            is FormBody.Parsed.Fields -> parsed.values
            is FormBody.Parsed.Refused -> {
                refuse(form, FormState(emptyMap(), mapOf(ProductForm.FORM to unreadable(parsed.refusal))))
                null
            }
        }

    private fun unreadable(refusal: FormBody.Refusal): String = when (refusal) {
        FormBody.Refusal.TOO_LARGE -> "The form is too large."
        FormBody.Refusal.NOT_A_FORM -> "The request was not a form."
        FormBody.Refusal.MALFORMED -> "The form could not be read."
    }

    private suspend fun StaffCall.notFound() = call.respondText("Not found", status = HttpStatusCode.NotFound)

    private fun StaffCall.pathSlug(): String? =
        call.parameters["slug"]?.let { (ProductRules.slug(it) as? Validation.Valid)?.value }

    private suspend fun <T> StaffCall.conclude(
        parsed: ProductForm.Result<T>,
        fields: Map<String, String>,
        slugField: String,
        form: FlowContent.(FormState) -> Unit,
        write: suspend (Actor, Reason, T) -> ProductResult<Product>,
    ) {
        when (parsed) {
            is ProductForm.Result.Invalid -> refuse(form, FormState(fields, parsed.errors))
            is ProductForm.Result.Valid -> when (val result = write(Actor.Staff(staff.userId), parsed.reason, parsed.value)) {
                is ProductResult.Ok -> {
                    call.response.header("HX-Redirect", "/panel/products/${result.value.slug}")
                    call.respondText("")
                }
                is ProductResult.Rejected -> refuse(form, FormState(fields, rejection(result.error, slugField)))
            }
        }
    }

    private suspend fun StaffCall.refuse(form: FlowContent.(FormState) -> Unit, state: FormState) {
        call.respondHtmlFragment(HttpStatusCode.UnprocessableEntity) { form(state) }
    }

    private fun rejection(error: ProductError, slugField: String): Map<String, String> = when (error) {
        is ProductError.SlugTaken -> mapOf(slugField to "Another product already uses that slug.")
        is ProductError.SlugLocked -> mapOf(slugField to "The product already has licenses, so its slug can no longer change.")
        is ProductError.RoleTaken -> mapOf(ProductForm.FORM to "Another product already gives that role.")
        is ProductError.PingRoleTaken -> mapOf(ProductForm.FORM to "That role is already a ping role, a product role, a subuser role or a retired role.")
        ProductError.SameRoles -> mapOf(ProductForm.FORM to "The ping role must differ from the product role.")
        is ProductError.GithubRepoTaken -> mapOf(ProductForm.FORM to "That repository already belongs to another product.")
        is ProductError.NotFound -> mapOf(ProductForm.FORM to "No such product.")
        is ProductError.AlreadyArchived -> mapOf(ProductForm.FORM to "The product is already archived.")
        is ProductError.ListingMissing -> mapOf(ProductForm.FORM to "The product has no listing on that marketplace.")
        ProductError.NothingToChange -> mapOf(ProductForm.FORM to "Nothing would change.")
    }

    private fun FlowContent.productTable(products: List<Product>) {
        table {
            thead {
                tr {
                    th { +"Slug" }
                    th { +"Name" }
                    th { +"Status" }
                    th { +"Listings" }
                    th { +"Version source" }
                }
            }
            tbody {
                for (product in products) {
                    tr {
                        td { a(href = "/panel/products/${product.slug}") { +product.slug } }
                        td { +product.name }
                        td { +product.status.name.lowercase() }
                        td { +product.listings.size.toString() }
                        td { +product.versionSource.orEmpty() }
                    }
                }
            }
        }
    }

    private fun FlowContent.detail(product: Product) {
        table {
            tbody {
                row("Slug", product.slug)
                row("Name", product.name)
                row("Status", product.status.name.lowercase())
                row("Role", product.discordRoleId?.toString() ?: "none")
                row("Ticket category", product.ticketCategoryId?.toString() ?: "none")
                row("Version source", product.versionSource.orEmpty())
                row("Supported versions", product.supportedVersions.orEmpty())
            }
        }
        p { +"Role and category are changed with /product in Discord." }
        h2 { +"Listings" }
        table {
            thead {
                tr {
                    th { +"Marketplace" }
                    th { +"URL" }
                    th { +"Price" }
                    th { +"" }
                }
            }
            tbody {
                for (listing in product.listings) {
                    tr {
                        td { +listing.marketplace.name }
                        td { +listing.url }
                        td { +"${price(listing.priceMinor)} ${listing.currency.name}" }
                        td { removeForm(product.slug, listing.marketplace, FormState.EMPTY) }
                    }
                }
            }
        }
        h2 { +"Set a listing" }
        listingForm(product.slug, FormState.EMPTY)
        h2 { +"Edit" }
        editForm(product.slug, FormState.EMPTY)
        if (product.status == ProductStatus.ACTIVE) {
            h2 { +"Archive" }
            archiveForm(product.slug, FormState.EMPTY)
        }
    }

    private fun TBODY.row(name: String, value: String) {
        tr {
            th { +name }
            td { +value }
        }
    }

    private fun price(minor: Int): String = "${minor / 100}.${(minor % 100).toString().padStart(2, '0')}"

    private fun FlowContent.createForm(state: FormState) = productForm(CREATE_FORM, "/panel/products", "Create", state) {
        text(CREATE_FORM, ProductForm.SLUG, "Slug", state, required = true, maxLength = ProductRules.MAX_SLUG)
        text(CREATE_FORM, ProductForm.NAME, "Name", state, required = true, maxLength = ProductRules.MAX_NAME)
        text(CREATE_FORM, ProductForm.VERSION_SOURCE, "Version source (https URL)", state, maxLength = ProductRules.MAX_URL)
        text(CREATE_FORM, ProductForm.SUPPORTED_VERSIONS, "Supported versions", state, maxLength = ProductRules.MAX_SUPPORTED_VERSIONS)
    }

    private fun FlowContent.editForm(slug: String, state: FormState) = productForm(EDIT_FORM, "/panel/products/$slug/edit", "Save", state) {
        p { +"Leave a field empty to keep it." }
        text(EDIT_FORM, ProductForm.NEW_SLUG, "New slug", state, maxLength = ProductRules.MAX_SLUG)
        text(EDIT_FORM, ProductForm.NAME, "Name", state, maxLength = ProductRules.MAX_NAME)
        text(EDIT_FORM, ProductForm.VERSION_SOURCE, "Version source (https URL)", state, maxLength = ProductRules.MAX_URL)
        clearBox(EDIT_FORM, ProductForm.CLEAR_VERSION_SOURCE, "Remove the version source", state)
        text(EDIT_FORM, ProductForm.SUPPORTED_VERSIONS, "Supported versions", state, maxLength = ProductRules.MAX_SUPPORTED_VERSIONS)
        clearBox(EDIT_FORM, ProductForm.CLEAR_SUPPORTED_VERSIONS, "Remove the supported versions", state)
    }

    private fun FlowContent.listingForm(slug: String, state: FormState) = productForm(LISTING_FORM, "/panel/products/$slug/listings", "Set listing", state) {
        val marketplaceId = "$LISTING_FORM-${ProductForm.MARKETPLACE}"
        val error = state.errors[ProductForm.MARKETPLACE]
        div {
            label { htmlFor = marketplaceId; +"Marketplace" }
            select {
                id = marketplaceId
                name = ProductForm.MARKETPLACE
                if (error != null) invalid(marketplaceId)
                for (marketplace in Marketplace.entries) {
                    option {
                        value = marketplace.name
                        selected = state.values[ProductForm.MARKETPLACE] == marketplace.name
                        +marketplace.name
                    }
                }
            }
            errorText(marketplaceId, error)
        }
        text(LISTING_FORM, ProductForm.URL, "URL", state, required = true, maxLength = ProductRules.MAX_URL)
        text(LISTING_FORM, ProductForm.PRICE, "Price, such as 9.99", state, required = true, maxLength = 8)
        val currencyId = "$LISTING_FORM-${ProductForm.CURRENCY}"
        val currencyError = state.errors[ProductForm.CURRENCY]
        div {
            label { htmlFor = currencyId; +"Currency" }
            select {
                id = currencyId
                name = ProductForm.CURRENCY
                if (currencyError != null) invalid(currencyId)
                for (currency in ListingCurrency.entries) {
                    option {
                        value = currency.name
                        selected = state.values[ProductForm.CURRENCY] == currency.name
                        +currency.name
                    }
                }
            }
            errorText(currencyId, currencyError)
        }
    }

    private fun FlowContent.removeForm(slug: String, marketplace: Marketplace, state: FormState) =
        productForm("remove-${marketplace.name}", "/panel/products/$slug/listings/${marketplace.name}/remove", "Remove", state, confirm = "Remove this listing?") {}

    private fun FlowContent.archiveForm(slug: String, state: FormState) =
        productForm(ARCHIVE_FORM, "/panel/products/$slug/archive", "Archive", state, confirm = "Archive this product? It leaves the public catalog.") {}

    /** Every form swaps itself for the answer: the fragment with errors on a refusal, a redirect after a write. */
    private fun FlowContent.productForm(
        formId: String,
        path: String,
        submit: String,
        state: FormState,
        confirm: String? = null,
        fields: FlowContent.() -> Unit,
    ) {
        form(action = path, method = FormMethod.post) {
            id = formId
            attributes["hx-post"] = path
            attributes["hx-target"] = "this"
            attributes["hx-swap"] = "outerHTML"
            if (confirm != null) attributes["hx-confirm"] = confirm
            state.errors[ProductForm.FORM]?.let { message ->
                p {
                    attributes["role"] = "alert"
                    +message
                }
            }
            fields()
            text(formId, ProductForm.REASON, "Reason", state, required = true, maxLength = Reason.MAX_LENGTH)
            button(type = ButtonType.submit) { +submit }
        }
    }

    private fun FlowContent.text(formId: String, name: String, caption: String, state: FormState, required: Boolean = false, maxLength: Int) {
        val fieldId = "$formId-$name"
        val error = state.errors[name]
        div {
            label { htmlFor = fieldId; +caption }
            input(type = InputType.text, name = name) {
                id = fieldId
                value = state.values[name].orEmpty()
                attributes["maxlength"] = maxLength.toString()
                if (required) attributes["required"] = "required"
                if (error != null) invalid(fieldId)
            }
            errorText(fieldId, error)
        }
    }

    private fun FlowContent.clearBox(formId: String, name: String, caption: String, state: FormState) {
        val fieldId = "$formId-$name"
        div {
            input(type = InputType.checkBox, name = name) {
                id = fieldId
                value = "1"
                checked = state.values.containsKey(name)
            }
            label { htmlFor = fieldId; +caption }
        }
    }

    private fun CommonAttributeGroupFacade.invalid(fieldId: String) {
        attributes["aria-invalid"] = "true"
        attributes["aria-describedby"] = "$fieldId-error"
    }

    private fun FlowContent.errorText(fieldId: String, error: String?) {
        if (error != null) p {
            id = "$fieldId-error"
            +error
        }
    }

    /** What a form shows: the values the staff member typed and the message under each field that was refused. */
    private class FormState(val values: Map<String, String>, val errors: Map<String, String>) {
        companion object {
            val EMPTY = FormState(emptyMap(), emptyMap())
        }
    }

    private companion object {
        const val CREATE_FORM = "create-form"
        const val EDIT_FORM = "edit-form"
        const val LISTING_FORM = "listing-form"
        const val ARCHIVE_FORM = "archive-form"
    }
}
