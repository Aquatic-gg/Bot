package gg.aquatic.bot.api.staff

import gg.aquatic.bot.api.ApiEndpoint
import gg.aquatic.bot.api.ApiError
import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.api.service.RejectionAudit
import gg.aquatic.bot.api.service.ReplayGuard
import gg.aquatic.bot.api.service.RequestSignature
import gg.aquatic.bot.api.service.ServiceAuth
import gg.aquatic.bot.api.service.StaffAuthorizer
import gg.aquatic.bot.api.write.WriteBody
import gg.aquatic.bot.http.HttpRoutes
import gg.aquatic.bot.lookup.MemberSearch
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
 * The member search for the website's admin tooling. It is a signed POST because the query is a person's name and must never
 * land in a URL or a log line: it is read from the signed body only. A call is trusted only with a valid service signature and
 * `licenses.read` held in Discord right now.
 */
class MemberSearchRoutes(
    signature: RequestSignature,
    replay: ReplayGuard,
    directory: StaffDirectory,
    permissions: RolePermissions,
    private val search: MemberSearch,
    rejections: RejectionAudit,
    guard: ApiRateGuard,
) : HttpRoutes {
    private val logger = LoggerFactory.getLogger(MemberSearchRoutes::class.java)
    private val authorizer = StaffAuthorizer(ServiceAuth(signature, replay, guard), directory, permissions, rejections)

    override fun Route.install() {
        post(ApiEndpoint.SEARCH_MEMBERS.path) {
            val endpoint = ApiEndpoint.SEARCH_MEMBERS
            val access = StaffAuthorizer.Access.READ
            if (!authorizer.admit(call, endpoint, access)) return@post
            val bytes = authorizer.body(call, endpoint, access) ?: return@post
            val caller = authorizer.authorize(call, endpoint, bytes, Permission.LICENSES_READ, access) ?: return@post
            try {
                val query = WriteBody.parse(bytes, FIELDS, reasonAllowed = false).string(QUERY).trim()
                if (query.length !in MIN_LENGTH..MAX_LENGTH || query.any { it.isISOControl() }) {
                    throw WriteBody.Invalid(ApiError.INVALID_FIELD, QUERY)
                }
                val matches = search.search(caller.actor, caller.roleIds, query, endpoint.path)
                    ?: return@post ApiError.DISCORD_UNAVAILABLE.respond(call)
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respondText(StaffJson.memberMatches(matches).toString(), ContentType.Application.Json, HttpStatusCode.OK)
            } catch (invalid: WriteBody.Invalid) {
                invalid.error.respond(call, invalid.field)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                logger.error("A member search over the API failed for staff member {}", caller.actor.discordUserId, failure)
                ApiError.INTERNAL.respond(call)
            }
        }
    }

    internal companion object {
        private const val QUERY = "query"
        private const val MIN_LENGTH = 3
        private const val MAX_LENGTH = 32

        /** The body fields the search reads; the contract test holds the spec to them. */
        val FIELDS = setOf(QUERY)
    }
}
