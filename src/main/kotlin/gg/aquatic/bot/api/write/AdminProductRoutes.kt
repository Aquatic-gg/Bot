package gg.aquatic.bot.api.write

import gg.aquatic.bot.api.ApiEndpoint
import gg.aquatic.bot.api.ApiError
import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.api.read.ProductJson
import gg.aquatic.bot.api.service.RejectionAudit
import gg.aquatic.bot.api.service.ReplayGuard
import gg.aquatic.bot.api.service.RequestSignature
import gg.aquatic.bot.api.service.ServiceAuth
import gg.aquatic.bot.api.service.StaffAuthorizer
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.http.HttpRoutes
import gg.aquatic.bot.staff.Permission
import gg.aquatic.bot.staff.RolePermissions
import gg.aquatic.bot.staff.StaffDirectory
import gg.aquatic.bot.product.Change
import gg.aquatic.bot.product.ListingCurrency
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductError
import gg.aquatic.bot.product.ProductResult
import gg.aquatic.bot.product.ProductRules
import gg.aquatic.bot.product.ProductService
import gg.aquatic.bot.product.Validation
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.delete
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory

/**
 * Registry writes for the website's admin tooling. A call is trusted only when it carries a valid service signature
 * and the staff member it names still has `products.manage` in Discord right now; the name alone proves nothing.
 * Only registry fields are writable here: the role and ticket category of a product stay with the `/product` command.
 */
class AdminProductRoutes(
    signature: RequestSignature,
    replay: ReplayGuard,
    directory: StaffDirectory,
    permissions: RolePermissions,
    private val products: ProductService,
    rejections: RejectionAudit,
    guard: ApiRateGuard,
) : HttpRoutes {
    private val logger = LoggerFactory.getLogger(AdminProductRoutes::class.java)
    private val authorizer = StaffAuthorizer(ServiceAuth(signature, replay, guard), directory, permissions, rejections)

    override fun Route.install() {
        post(ApiEndpoint.CREATE_PRODUCT.path) {
            serve(call, ApiEndpoint.CREATE_PRODUCT, CREATE_FIELDS) { actor, body ->
                val reason = body.reason()
                val slug = ProductRules.slug(body.string(SLUG)).orInvalid(SLUG)
                val name = ProductRules.name(body.string(NAME)).orInvalid(NAME)
                val source = versionSource(body.change(VERSION_SOURCE))
                val versions = supportedVersions(body.change(SUPPORTED_VERSIONS))
                val input = ProductRules.input(slug, name, null, null, source.valueOrNull(), versions.valueOrNull()).orInvalid(SLUG)
                products.create(actor, reason, input)
            }
        }
        patch(ApiEndpoint.UPDATE_PRODUCT.path) {
            serve(call, ApiEndpoint.UPDATE_PRODUCT, UPDATE_FIELDS) { actor, body ->
                val reason = body.reason()
                val slug = pathSlug(call)
                val patch = ProductRules.patch(
                    newSlug = body.optionalString(SLUG)?.let { ProductRules.slug(it).orInvalid(SLUG) },
                    name = body.optionalString(NAME)?.let { ProductRules.name(it).orInvalid(NAME) },
                    versionSource = versionSource(body.change(VERSION_SOURCE)),
                    supportedVersions = supportedVersions(body.change(SUPPORTED_VERSIONS)),
                ).orInvalid(NAME)
                products.update(actor, reason, slug, patch)
            }
        }
        post(ApiEndpoint.ARCHIVE_PRODUCT.path) {
            serve(call, ApiEndpoint.ARCHIVE_PRODUCT, emptySet()) { actor, body -> products.archive(actor, body.reason(), pathSlug(call)) }
        }
        put(ApiEndpoint.SET_LISTING.path) {
            serve(call, ApiEndpoint.SET_LISTING, LISTING_FIELDS) { actor, body ->
                val reason = body.reason()
                val slug = pathSlug(call)
                val marketplace = pathMarketplace(call)
                val input = ProductRules.listing(marketplace, body.string(URL), price(body.int(AMOUNT_MINOR)), currency(body.string(CURRENCY)))
                    .orInvalid(URL)
                products.setListing(actor, reason, slug, input)
            }
        }
        delete(ApiEndpoint.REMOVE_LISTING.path) {
            serve(call, ApiEndpoint.REMOVE_LISTING, emptySet()) { actor, body ->
                products.removeListing(actor, body.reason(), pathSlug(call), pathMarketplace(call))
            }
        }
    }

    private suspend fun serve(
        call: ApplicationCall,
        endpoint: ApiEndpoint,
        allowed: Set<String>,
        write: suspend (Actor.Staff, WriteBody) -> ProductResult<Product>,
    ) {
        if (!authorizer.admit(call, endpoint, StaffAuthorizer.Access.WRITE)) return
        val bytes = authorizer.body(call, endpoint, StaffAuthorizer.Access.WRITE) ?: return
        val actor = authorizer.authorize(call, endpoint, bytes, Permission.PRODUCTS_MANAGE, StaffAuthorizer.Access.WRITE)?.actor ?: return
        try {
            respond(call, write(actor, WriteBody.parse(bytes, allowed)))
        } catch (invalid: WriteBody.Invalid) {
            invalid.error.respond(call, invalid.field)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger.error("A product write over the API failed for staff member {}", actor.discordUserId, failure)
            ApiError.INTERNAL.respond(call)
        }
    }

    private suspend fun respond(call: ApplicationCall, result: ProductResult<Product>) {
        when (result) {
            is ProductResult.Ok -> {
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respondText(ProductJson.product(result.value.toView()).toString(), ContentType.Application.Json, HttpStatusCode.OK)
            }
            is ProductResult.Rejected -> apiError(result.error).respond(call)
        }
    }

    private fun apiError(error: ProductError): ApiError = when (error) {
        is ProductError.SlugTaken -> ApiError.SLUG_TAKEN
        is ProductError.SlugLocked -> ApiError.SLUG_LOCKED
        is ProductError.NotFound -> ApiError.NOT_FOUND
        is ProductError.AlreadyArchived -> ApiError.ALREADY_ARCHIVED
        is ProductError.ListingMissing -> ApiError.LISTING_MISSING
        ProductError.NothingToChange -> ApiError.NOTHING_TO_CHANGE
        // The write API never sets a role or a source, so none of these can clash.
        is ProductError.RoleTaken, is ProductError.PingRoleTaken, ProductError.SameRoles, is ProductError.GithubRepoTaken -> ApiError.INTERNAL
    }

    private fun pathSlug(call: RoutingCall): String =
        ProductRules.slug(call.pathParameters["slug"].orEmpty()).orInvalid(SLUG)

    private fun pathMarketplace(call: RoutingCall): Marketplace =
        Marketplace.entries.firstOrNull { it.name.equals(call.pathParameters["marketplace"], ignoreCase = true) }
            ?: throw WriteBody.Invalid(ApiError.INVALID_FIELD, MARKETPLACE)

    private fun versionSource(change: Change<String>): Change<String> = checked(change, VERSION_SOURCE, ProductRules::versionSource)

    private fun supportedVersions(change: Change<String>): Change<String> =
        checked(change, SUPPORTED_VERSIONS, ProductRules::supportedVersions)

    private fun checked(change: Change<String>, field: String, check: (String) -> Validation<String>): Change<String> =
        if (change is Change.To && change.value != null) Change.To(check(change.value).orInvalid(field)) else change

    private fun Change<String>.valueOrNull(): String? = (this as? Change.To)?.value

    private fun price(amountMinor: Int): String {
        if (amountMinor !in 0..MAX_AMOUNT_MINOR) throw WriteBody.Invalid(ApiError.INVALID_FIELD, AMOUNT_MINOR)
        return "${amountMinor / 100}.${(amountMinor % 100).toString().padStart(2, '0')}"
    }

    private fun currency(raw: String): String {
        if (ListingCurrency.entries.none { it.name == raw.trim().uppercase() }) throw WriteBody.Invalid(ApiError.INVALID_FIELD, CURRENCY)
        return raw
    }

    private fun <T> Validation<T>.orInvalid(field: String): T = when (this) {
        is Validation.Valid -> value
        is Validation.Invalid -> throw WriteBody.Invalid(ApiError.INVALID_FIELD, field)
    }

    private companion object {
        const val SLUG = "slug"
        const val NAME = "name"
        const val VERSION_SOURCE = "versionSource"
        const val SUPPORTED_VERSIONS = "supportedVersions"
        const val URL = "url"
        const val AMOUNT_MINOR = "amountMinor"
        const val CURRENCY = "currency"
        const val MARKETPLACE = "marketplace"
        const val MAX_AMOUNT_MINOR = ProductRules.MAX_PRICE * 100

        val CREATE_FIELDS = setOf(SLUG, NAME, VERSION_SOURCE, SUPPORTED_VERSIONS)
        val UPDATE_FIELDS = setOf(SLUG, NAME, VERSION_SOURCE, SUPPORTED_VERSIONS)
        val LISTING_FIELDS = setOf(URL, AMOUNT_MINOR, CURRENCY)
    }
}
