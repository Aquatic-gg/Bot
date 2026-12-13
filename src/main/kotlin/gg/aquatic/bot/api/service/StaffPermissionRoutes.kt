package gg.aquatic.bot.api.service

import gg.aquatic.bot.api.ApiEndpoint
import gg.aquatic.bot.api.ApiError
import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.api.write.RejectionAudit
import gg.aquatic.bot.api.write.ReplayGuard
import gg.aquatic.bot.api.write.RequestSignature
import gg.aquatic.bot.http.HttpRoutes
import gg.aquatic.bot.staff.MemberRoles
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.slf4j.LoggerFactory

/**
 * Tells the website which permission keys a staff member holds right now. The call is signed with an empty body and
 * the member it names is the one asked about; the answer lists keys only, never the role ids or names behind them.
 */
class StaffPermissionRoutes(
    signature: RequestSignature,
    replay: ReplayGuard,
    private val directory: StaffDirectory,
    private val permissions: RolePermissions,
    private val rejections: RejectionAudit,
    private val guard: ApiRateGuard,
) : HttpRoutes {
    private val logger = LoggerFactory.getLogger(StaffPermissionRoutes::class.java)
    private val auth = ServiceAuth(signature, replay, guard)

    override fun Route.install() {
        get(ApiEndpoint.STAFF_PERMISSIONS.path) { serve(call) }
    }

    private suspend fun serve(call: ApplicationCall) {
        if (!guard.admitClient(call)) return
        val userId = auth.actor(call, ApiEndpoint.STAFF_PERMISSIONS, NO_BODY, rejections::readRejected) ?: return
        val roles = try {
            directory.roles(userId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger.warn("The roles of staff member {} could not be read", userId, failure)
            MemberRoles.Unavailable
        }
        val granted = when (roles) {
            MemberRoles.Unavailable -> return ApiError.DISCORD_UNAVAILABLE.respond(call)
            MemberRoles.NotMember -> emptySet()
            is MemberRoles.Member -> permissions.permissionsFor(roles.roleIds)
        }
        val body = JsonObject(
            mapOf(
                "userId" to JsonPrimitive(userId.toString()),
                "permissions" to JsonArray(Permission.entries.filter { it in granted }.map { JsonPrimitive(it.key) }),
            ),
        )
        call.response.header(HttpHeaders.CacheControl, "no-store")
        call.respondText(body.toString(), ContentType.Application.Json, HttpStatusCode.OK)
    }

    private companion object {
        val NO_BODY = ByteArray(0)
    }
}
