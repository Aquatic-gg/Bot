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
import gg.aquatic.bot.http.HttpRoutes
import gg.aquatic.bot.lookup.UserLookup
import gg.aquatic.bot.staff.Permission
import gg.aquatic.bot.staff.RolePermissions
import gg.aquatic.bot.staff.StaffDirectory
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import org.slf4j.LoggerFactory

/**
 * Staff reads of one member and one license for the website's admin tooling. A call is trusted only with a valid service
 * signature and `licenses.read` held in Discord right now. The lookup itself records the access; the answer is never
 * cached because it names a member's licenses.
 */
class UserLookupRoutes(
    signature: RequestSignature,
    replay: ReplayGuard,
    directory: StaffDirectory,
    permissions: RolePermissions,
    private val lookup: UserLookup,
    rejections: RejectionAudit,
    guard: ApiRateGuard,
) : HttpRoutes {
    private val logger = LoggerFactory.getLogger(UserLookupRoutes::class.java)
    private val authorizer = StaffAuthorizer(ServiceAuth(signature, replay, guard), directory, permissions, rejections)

    override fun Route.install() {
        get(ApiEndpoint.LOOKUP_USER.path) {
            serve(call, ApiEndpoint.LOOKUP_USER) { caller ->
                StaffJson.profile(lookup.profile(caller.actor, caller.roleIds, PathParams.id(call, USER_ID), ApiEndpoint.LOOKUP_USER.path))
            }
        }
        get(ApiEndpoint.GET_LICENSE.path) {
            serve(call, ApiEndpoint.GET_LICENSE) { caller ->
                lookup.license(caller.actor, caller.roleIds, PathParams.id(call, LICENSE_ID), ApiEndpoint.GET_LICENSE.path)
                    ?.let(StaffJson::detail)
            }
        }
    }

    /** [read] answers the body, or null for a license that does not exist. */
    private suspend fun serve(call: ApplicationCall, endpoint: ApiEndpoint, read: suspend (StaffCaller) -> JsonObject?) {
        if (!authorizer.admit(call, endpoint, StaffAuthorizer.Access.READ)) return
        val caller = authorizer.authorize(call, endpoint, NO_BODY, Permission.LICENSES_READ, StaffAuthorizer.Access.READ) ?: return
        try {
            val body = read(caller) ?: return ApiError.NOT_FOUND.respond(call)
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respondText(body.toString(), ContentType.Application.Json, HttpStatusCode.OK)
        } catch (invalid: WriteBody.Invalid) {
            invalid.error.respond(call, invalid.field)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger.error("A staff lookup over the API failed for staff member {}", caller.actor.discordUserId, failure)
            ApiError.INTERNAL.respond(call)
        }
    }

    private companion object {
        const val USER_ID = "userId"
        const val LICENSE_ID = "licenseId"
        val NO_BODY = ByteArray(0)
    }
}
