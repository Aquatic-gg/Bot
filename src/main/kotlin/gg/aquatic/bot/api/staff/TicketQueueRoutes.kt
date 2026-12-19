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
import gg.aquatic.bot.audit.AuditLog
import gg.aquatic.bot.http.HttpRoutes
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.product.ProductRules
import gg.aquatic.bot.product.Validation
import gg.aquatic.bot.staff.Permission
import gg.aquatic.bot.staff.RolePermissions
import gg.aquatic.bot.staff.StaffDirectory
import gg.aquatic.bot.ticket.TicketQueue
import gg.aquatic.bot.ticket.TicketQueueFilter
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import java.time.Instant
import java.time.format.DateTimeParseException

/**
 * The ticket queue for the website's admin tooling. It is a signed POST because the signature does not cover a query string:
 * every filter and the paging position are read from the signed body only. A call is trusted only with a valid service
 * signature and `tickets.read` held in Discord right now; a page larger than [AuditLog.MAX_PAGE] is refused and audited.
 */
class TicketQueueRoutes(
    signature: RequestSignature,
    replay: ReplayGuard,
    directory: StaffDirectory,
    permissions: RolePermissions,
    private val queue: TicketQueue,
    private val catalog: ProductCatalog,
    private val rejections: RejectionAudit,
    guard: ApiRateGuard,
) : HttpRoutes {
    private val logger = LoggerFactory.getLogger(TicketQueueRoutes::class.java)
    private val authorizer = StaffAuthorizer(ServiceAuth(signature, replay, guard), directory, permissions, rejections)

    override fun Route.install() {
        post(ApiEndpoint.SEARCH_TICKETS.path) {
            val endpoint = ApiEndpoint.SEARCH_TICKETS
            val access = StaffAuthorizer.Access.READ
            if (!authorizer.admit(call, endpoint, access)) return@post
            val bytes = authorizer.body(call, endpoint, access) ?: return@post
            val caller = authorizer.authorize(call, endpoint, bytes, Permission.TICKETS_READ, access) ?: return@post
            try {
                val body = WriteBody.parse(bytes, FIELDS, reasonAllowed = false)
                val limit = body.optionalInt(LIMIT) ?: DEFAULT_LIMIT
                if (limit > AuditLog.MAX_PAGE) {
                    rejections.readDenied(endpoint.path, caller.actor.discordUserId, "limit_exceeded")
                    return@post ApiError.INVALID_FIELD.respond(call, LIMIT)
                }
                if (limit < 1) throw WriteBody.Invalid(ApiError.INVALID_FIELD, LIMIT)
                val ticketId = body.optionalString(ID)?.let { PathParams.id(it, ID) }
                val openerId = body.optionalString(OPENER)?.let { PathParams.id(it, OPENER) }
                val state = when (body.optionalString(STATE)) {
                    null -> if (ticketId != null || openerId != null) TicketQueueFilter.State.ANY else TicketQueueFilter.State.OPEN
                    "open" -> TicketQueueFilter.State.OPEN
                    "closed" -> TicketQueueFilter.State.CLOSED
                    "any" -> TicketQueueFilter.State.ANY
                    else -> throw WriteBody.Invalid(ApiError.INVALID_FIELD, STATE)
                }
                val categoryId = body.optionalString(CATEGORY)?.let { PathParams.id(it, CATEGORY) }
                val assigneeId = body.optionalString(ASSIGNEE)?.let { PathParams.id(it, ASSIGNEE) }
                val before = body.optionalString(BEFORE)?.let { PathParams.id(it, BEFORE) }
                val olderThan = body.optionalString(OLDER_THAN)?.let(::instant)
                val slug = body.optionalString(PRODUCT)?.let { raw ->
                    when (val checked = ProductRules.slug(raw.trim())) {
                        is Validation.Valid -> checked.value
                        is Validation.Invalid -> throw WriteBody.Invalid(ApiError.INVALID_FIELD, PRODUCT)
                    }
                }
                val product = slug?.let { catalog.admin(it) ?: return@post ApiError.NOT_FOUND.respond(call) }
                val filter = TicketQueueFilter(state, product?.id, categoryId, assigneeId, olderThan, ticketId, openerId)
                val page = queue.list(caller.actor, caller.roleIds, filter, before, limit, endpoint.path)
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respondText(StaffJson.ticketPage(page, queue.guildId).toString(), ContentType.Application.Json, HttpStatusCode.OK)
            } catch (invalid: WriteBody.Invalid) {
                invalid.error.respond(call, invalid.field)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                logger.error("A ticket queue read over the API failed for staff member {}", caller.actor.discordUserId, failure)
                ApiError.INTERNAL.respond(call)
            }
        }
    }

    private fun instant(raw: String): Instant {
        val parsed = try {
            Instant.parse(raw)
        } catch (invalid: DateTimeParseException) {
            throw WriteBody.Invalid(ApiError.INVALID_FIELD, OLDER_THAN)
        }
        if (parsed.isBefore(MIN_TIME) || parsed.isAfter(MAX_TIME)) throw WriteBody.Invalid(ApiError.INVALID_FIELD, OLDER_THAN)
        return parsed
    }

    internal companion object {
        private const val STATE = "state"
        private const val ID = "id"
        private const val OPENER = "opener"
        private const val PRODUCT = "product"
        private const val CATEGORY = "category"
        private const val ASSIGNEE = "assignee"
        private const val OLDER_THAN = "olderThan"
        private const val LIMIT = "limit"
        private const val BEFORE = "before"
        private const val DEFAULT_LIMIT = 25
        private val MIN_TIME = Instant.parse("2000-01-01T00:00:00Z")
        private val MAX_TIME = Instant.parse("2100-01-01T00:00:00Z")

        /** The body fields the search reads; the contract test holds the spec to them. */
        val FIELDS = setOf(STATE, ID, OPENER, PRODUCT, CATEGORY, ASSIGNEE, OLDER_THAN, LIMIT, BEFORE)
    }
}
