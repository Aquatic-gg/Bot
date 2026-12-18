package gg.aquatic.bot.api.staff

import gg.aquatic.bot.api.ApiEndpoint
import gg.aquatic.bot.api.ApiError
import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.api.service.RejectionAudit
import gg.aquatic.bot.api.service.ReplayGuard
import gg.aquatic.bot.api.service.RequestSignature
import gg.aquatic.bot.api.service.ServiceAuth
import gg.aquatic.bot.api.service.StaffAuthorizer
import gg.aquatic.bot.api.service.StaffCaller
import gg.aquatic.bot.api.write.PathParams
import gg.aquatic.bot.api.write.WriteBody
import gg.aquatic.bot.audit.AuditLog
import gg.aquatic.bot.http.HttpRoutes
import gg.aquatic.bot.license.LicenseFilter
import gg.aquatic.bot.license.LicenseSort
import gg.aquatic.bot.license.LicenseState
import gg.aquatic.bot.lookup.LicenseCursors
import gg.aquatic.bot.lookup.StaffLists
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.product.ProductRules
import gg.aquatic.bot.product.Validation
import gg.aquatic.bot.staff.Permission
import gg.aquatic.bot.staff.RolePermissions
import gg.aquatic.bot.staff.StaffDirectory
import gg.aquatic.bot.subuser.SubuserGrantFilter
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import org.slf4j.LoggerFactory
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeParseException

/**
 * The paged staff lists across members for the website's admin tooling: licenses, open subuser grants and active
 * punishments. Like the audit search each is a signed POST, so every filter and the paging position are read from the
 * signed body only and a query string changes nothing. A call is trusted only with a valid service signature and
 * `licenses.read` held in Discord right now; a page larger than [AuditLog.MAX_PAGE] is refused and audited.
 */
class StaffListRoutes(
    signature: RequestSignature,
    replay: ReplayGuard,
    directory: StaffDirectory,
    permissions: RolePermissions,
    private val lists: StaffLists,
    private val catalog: ProductCatalog,
    private val rejections: RejectionAudit,
    guard: ApiRateGuard,
) : HttpRoutes {
    private val logger = LoggerFactory.getLogger(StaffListRoutes::class.java)
    private val authorizer = StaffAuthorizer(ServiceAuth(signature, replay, guard), directory, permissions, rejections)

    override fun Route.install() {
        post(ApiEndpoint.SEARCH_LICENSES.path) {
            serve(call, ApiEndpoint.SEARCH_LICENSES, FIELDS_LICENSES) { caller, body, limit ->
                val sort = when (body.optionalString(SORT)) {
                    null, "newest" -> LicenseSort.NEWEST
                    "expiry" -> LicenseSort.EXPIRY
                    else -> throw WriteBody.Invalid(ApiError.INVALID_FIELD, SORT)
                }
                val cursor = body.optionalString(CURSOR)?.let { LicenseCursors.decode(it, sort) ?: throw WriteBody.Invalid(ApiError.INVALID_FIELD, CURSOR) }
                val state = when (body.optionalString(STATE)) {
                    null -> null
                    "active" -> LicenseState.ACTIVE
                    "suspended" -> LicenseState.SUSPENDED
                    "expired" -> LicenseState.EXPIRED
                    else -> throw WriteBody.Invalid(ApiError.INVALID_FIELD, STATE)
                }
                val holder = body.optionalString(HOLDER)?.let { PathParams.id(it, HOLDER) }
                val expiresBefore = body.optionalString(EXPIRES_BEFORE)?.let(::instant)
                val slug = body.optionalString(PRODUCT)?.let(::slug)
                val productId = slug?.let { catalog.admin(it)?.id ?: return@serve null }
                StaffJson.licensePage(
                    lists.licenses(
                        caller.actor, caller.roleIds, LicenseFilter(productId, state, holder, expiresBefore), sort, cursor, limit,
                        ApiEndpoint.SEARCH_LICENSES.path,
                    ),
                )
            }
        }
        post(ApiEndpoint.SEARCH_SUBUSERS.path) {
            serve(call, ApiEndpoint.SEARCH_SUBUSERS, FIELDS_SUBUSERS) { caller, body, limit ->
                val holder = body.optionalString(HOLDER)?.let { PathParams.id(it, HOLDER) }
                val grantee = body.optionalString(GRANTEE)?.let { PathParams.id(it, GRANTEE) }
                val before = body.optionalString(BEFORE)?.let { PathParams.id(it, BEFORE) }
                val slug = body.optionalString(PRODUCT)?.let(::slug)
                val productId = slug?.let { catalog.admin(it)?.id ?: return@serve null }
                StaffJson.subuserPage(
                    lists.subusers(caller.actor, caller.roleIds, SubuserGrantFilter(holder, grantee, productId), before, limit, ApiEndpoint.SEARCH_SUBUSERS.path),
                )
            }
        }
        post(ApiEndpoint.SEARCH_PUNISHMENTS.path) {
            serve(call, ApiEndpoint.SEARCH_PUNISHMENTS, FIELDS_PUNISHMENTS) { caller, body, limit ->
                val before = body.optionalString(BEFORE)?.let { PathParams.id(it, BEFORE) }
                StaffJson.activePunishmentPage(lists.activePunishments(caller.actor, caller.roleIds, before, limit, ApiEndpoint.SEARCH_PUNISHMENTS.path))
            }
        }
    }

    /** [read] answers the page, or null for a product that does not exist. */
    private suspend fun serve(
        call: ApplicationCall,
        endpoint: ApiEndpoint,
        fields: Set<String>,
        read: suspend (StaffCaller, WriteBody, Int) -> JsonObject?,
    ) {
        val access = StaffAuthorizer.Access.READ
        if (!authorizer.admit(call, endpoint, access)) return
        val bytes = authorizer.body(call, endpoint, access) ?: return
        val caller = authorizer.authorize(call, endpoint, bytes, Permission.LICENSES_READ, access) ?: return
        try {
            val body = WriteBody.parse(bytes, fields, reasonAllowed = false)
            val limit = body.optionalInt(LIMIT) ?: DEFAULT_LIMIT
            if (limit > AuditLog.MAX_PAGE) {
                rejections.readDenied(endpoint.path, caller.actor.discordUserId, "limit_exceeded")
                return ApiError.INVALID_FIELD.respond(call, LIMIT)
            }
            if (limit < 1) throw WriteBody.Invalid(ApiError.INVALID_FIELD, LIMIT)
            val page = read(caller, body, limit) ?: return ApiError.NOT_FOUND.respond(call)
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respondText(page.toString(), ContentType.Application.Json, HttpStatusCode.OK)
        } catch (invalid: WriteBody.Invalid) {
            invalid.error.respond(call, invalid.field)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger.error("A staff list over the API failed for staff member {}", caller.actor.discordUserId, failure)
            ApiError.INTERNAL.respond(call)
        }
    }

    private fun slug(raw: String): String = when (val checked = ProductRules.slug(raw.trim())) {
        is Validation.Valid -> checked.value
        is Validation.Invalid -> throw WriteBody.Invalid(ApiError.INVALID_FIELD, PRODUCT)
    }

    private fun instant(raw: String): Instant {
        val parsed = try {
            Instant.parse(raw)
        } catch (_: DateTimeParseException) {
            throw WriteBody.Invalid(ApiError.INVALID_FIELD, EXPIRES_BEFORE)
        }
        if (parsed.atOffset(ZoneOffset.UTC).year !in MIN_YEAR..MAX_YEAR) throw WriteBody.Invalid(ApiError.INVALID_FIELD, EXPIRES_BEFORE)
        return parsed
    }

    internal companion object {
        private const val PRODUCT = "product"
        private const val STATE = "state"
        private const val HOLDER = "holder"
        private const val GRANTEE = "grantee"
        private const val EXPIRES_BEFORE = "expiresBefore"
        private const val SORT = "sort"
        private const val LIMIT = "limit"
        private const val CURSOR = "cursor"
        private const val BEFORE = "before"
        private const val DEFAULT_LIMIT = 25
        private const val MIN_YEAR = 2000
        private const val MAX_YEAR = 2100

        /** The body fields each search reads; the contract test holds the spec to them. */
        val FIELDS_LICENSES = setOf(PRODUCT, STATE, HOLDER, EXPIRES_BEFORE, SORT, LIMIT, CURSOR)
        val FIELDS_SUBUSERS = setOf(HOLDER, GRANTEE, PRODUCT, LIMIT, BEFORE)
        val FIELDS_PUNISHMENTS = setOf(LIMIT, BEFORE)
    }
}
