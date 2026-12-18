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

    /** The per-client limit; a refused call has been answered with 429 and audited as `rate_limited`. */
    suspend fun admit(call: ApplicationCall, endpoint: ApiEndpoint, access: Access): Boolean {
        if (auth.admitClient(call)) return true
        reject(access, endpoint.path, "rate_limited")
        return false
    }

    /** The body of a signed call, or null after one over the limit has been answered with 413 and audited as `payload_too_large`. */
    suspend fun body(
        call: ApplicationCall,
        endpoint: ApiEndpoint,
        access: Access,
        maxBytes: Int = SignedBody.MAX_BYTES,
    ): ByteArray? {
        val bytes = SignedBody.read(call, maxBytes)
        if (bytes == null) reject(access, endpoint.path, "payload_too_large")
        return bytes
    }

    private suspend fun reject(access: Access, path: String, code: String) {
        if (access == Access.WRITE) rejections.rejected(path, code) else rejections.readRejected(path, code)
    }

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
