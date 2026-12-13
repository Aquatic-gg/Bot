package gg.aquatic.bot.api.service

import gg.aquatic.bot.api.ApiEndpoint
import gg.aquatic.bot.api.ApiError
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.staff.MemberRoles
import gg.aquatic.bot.staff.Permission
import gg.aquatic.bot.staff.RolePermissions
import gg.aquatic.bot.staff.StaffDirectory
import io.ktor.server.application.ApplicationCall
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory

/**
 * The shared check of every staff route of the signed API: signature and replay through [ServiceAuth], then the roles the
 * named member holds in Discord right now, then the one permission the route needs. Each refusal is answered and audited
 * here, as a write or a read refusal by [Access], so a route only sees a caller that may act.
 */
class StaffAuthorizer(
    private val auth: ServiceAuth,
    private val directory: StaffDirectory,
    private val permissions: RolePermissions,
    private val rejections: RejectionAudit,
) {
    /** Whether a call reads or writes; it picks the audit kind of a refusal. */
    enum class Access { READ, WRITE }

    private val logger = LoggerFactory.getLogger(StaffAuthorizer::class.java)

    /** The caller, or null after the refusal has been answered and audited. */
    suspend fun authorize(
        call: ApplicationCall,
        endpoint: ApiEndpoint,
        body: ByteArray,
        permission: Permission,
        access: Access,
    ): StaffCaller? {
        val rejected: suspend (String, String) -> Unit = if (access == Access.WRITE) rejections::rejected else rejections::readRejected
        val staffId = auth.actor(call, endpoint, body, rejected) ?: return null
        val roles = try {
            directory.roles(staffId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger.warn("The roles of staff member {} could not be read", staffId, failure)
            MemberRoles.Unavailable
        }
        return when (roles) {
            MemberRoles.Unavailable -> {
                ApiError.DISCORD_UNAVAILABLE.respond(call)
                null
            }
            MemberRoles.NotMember -> forbidden(call, endpoint.path, staffId, "not_staff", access)
            is MemberRoles.Member -> {
                if (permission in permissions.permissionsFor(roles.roleIds)) {
                    StaffCaller(Actor.Staff(staffId), roles.roleIds)
                } else {
                    forbidden(call, endpoint.path, staffId, "missing_permission", access)
                }
            }
        }
    }

    private suspend fun forbidden(call: ApplicationCall, path: String, actorId: Long, code: String, access: Access): StaffCaller? {
        if (access == Access.WRITE) rejections.denied(path, actorId, code) else rejections.readDenied(path, actorId, code)
        ApiError.FORBIDDEN.respond(call)
        return null
    }
}
