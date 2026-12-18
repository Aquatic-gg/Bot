package gg.aquatic.bot.api.staff

import gg.aquatic.bot.api.ApiEndpoint
import gg.aquatic.bot.api.ApiError
import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.api.service.RejectionAudit
import gg.aquatic.bot.api.service.ReplayGuard
import gg.aquatic.bot.api.service.RequestSignature
import gg.aquatic.bot.api.service.ServiceAuth
import gg.aquatic.bot.api.service.StaffAuthorizer
import gg.aquatic.bot.api.write.PathParams
import gg.aquatic.bot.api.write.WriteBody
import gg.aquatic.bot.audit.AuditFilter
import gg.aquatic.bot.audit.AuditLog
import gg.aquatic.bot.audit.AuditQuery
import gg.aquatic.bot.http.HttpRoutes
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.product.ProductRules
import gg.aquatic.bot.product.Validation
import gg.aquatic.bot.staff.Permission
import gg.aquatic.bot.staff.RolePermissions
import gg.aquatic.bot.staff.StaffDirectory
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory

/**
 * The paged audit trail for the website's admin tooling, showing what `/audit` shows. It is a signed POST because the
 * signature does not cover a query string: every filter and the paging position are read from the signed body only, so
 * nothing the signature does not vouch for can change what is read. A call is trusted only with a valid service signature
 * and `audit.read` held in Discord right now; a page larger than [AuditLog.MAX_PAGE] is refused and audited.
 */
class AuditRoutes(
    signature: RequestSignature,
    replay: ReplayGuard,
    directory: StaffDirectory,
    permissions: RolePermissions,
    private val query: AuditQuery,
    private val catalog: ProductCatalog,
    private val rejections: RejectionAudit,
    guard: ApiRateGuard,
) : HttpRoutes {
    private val logger = LoggerFactory.getLogger(AuditRoutes::class.java)
    private val authorizer = StaffAuthorizer(ServiceAuth(signature, replay, guard), directory, permissions, rejections)

    override fun Route.install() {
        post(ApiEndpoint.SEARCH_AUDIT.path) {
            val endpoint = ApiEndpoint.SEARCH_AUDIT
            val access = StaffAuthorizer.Access.READ
            if (!authorizer.admit(call, endpoint, access)) return@post
            val bytes = authorizer.body(call, endpoint, access) ?: return@post
            val caller = authorizer.authorize(call, endpoint, bytes, Permission.AUDIT_READ, access) ?: return@post
            try {
                val body = WriteBody.parse(bytes, FIELDS, reasonAllowed = false)
                val limit = body.optionalInt(LIMIT) ?: DEFAULT_LIMIT
                if (limit > AuditLog.MAX_PAGE) {
                    rejections.readDenied(endpoint.path, caller.actor.discordUserId, "limit_exceeded")
                    return@post ApiError.INVALID_FIELD.respond(call, LIMIT)
                }
                if (limit < 1) throw WriteBody.Invalid(ApiError.INVALID_FIELD, LIMIT)
                val userId = body.optionalString(USER_ID)?.let { PathParams.id(it, USER_ID) }
                val actorId = body.optionalString(ACTOR_ID)?.let { PathParams.id(it, ACTOR_ID) }
                val before = body.optionalString(BEFORE)?.let { PathParams.id(it, BEFORE) }
                val slug = body.optionalString(PRODUCT)?.let { raw ->
                    when (val checked = ProductRules.slug(raw.trim())) {
                        is Validation.Valid -> checked.value
                        is Validation.Invalid -> throw WriteBody.Invalid(ApiError.INVALID_FIELD, PRODUCT)
                    }
                }
                if (userId == null && slug == null && actorId == null) throw WriteBody.Invalid(ApiError.INVALID_FIELD)
                if (userId != null && slug != null) throw WriteBody.Invalid(ApiError.INVALID_FIELD, PRODUCT)
                val product = slug?.let { catalog.admin(it) ?: return@post ApiError.NOT_FOUND.respond(call) }
                val slice = query.search(caller.actor, caller.roleIds, AuditFilter(userId, product?.id, actorId), limit, before, endpoint.path)
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respondText(StaffJson.auditSlice(slice).toString(), ContentType.Application.Json, HttpStatusCode.OK)
            } catch (invalid: WriteBody.Invalid) {
                invalid.error.respond(call, invalid.field)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                logger.error("An audit search over the API failed for staff member {}", caller.actor.discordUserId, failure)
                ApiError.INTERNAL.respond(call)
            }
        }
    }

    internal companion object {
        private const val USER_ID = "userId"
        private const val ACTOR_ID = "actorId"
        private const val PRODUCT = "product"
        private const val LIMIT = "limit"
        private const val BEFORE = "before"
        private const val DEFAULT_LIMIT = 25

        /** The body fields the search reads; the contract test holds the spec to them. */
        val FIELDS = setOf(USER_ID, ACTOR_ID, PRODUCT, LIMIT, BEFORE)
    }
}
