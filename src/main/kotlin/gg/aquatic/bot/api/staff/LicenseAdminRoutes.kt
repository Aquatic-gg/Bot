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
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.command.DurationInput
import gg.aquatic.bot.http.HttpRoutes
import gg.aquatic.bot.license.LicenseResult
import gg.aquatic.bot.license.LicenseService
import gg.aquatic.bot.lookup.UserProfile
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.staff.Permission
import gg.aquatic.bot.staff.RolePermissions
import gg.aquatic.bot.staff.StaffDirectory
import gg.aquatic.bot.subuser.StaffRemoveResult
import gg.aquatic.bot.subuser.SubuserService
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.delete
import io.ktor.server.routing.post
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import org.slf4j.LoggerFactory
import java.time.Duration

/**
 * License and subuser writes for the website's admin tooling, through the same services as `/license` and `/subuser`.
 * A call is trusted only with a valid service signature and `licenses.manage` held in Discord right now, and every write
 * carries the staff member's reason into the audit entry. Products are named by slug as the commands name them.
 */
class LicenseAdminRoutes(
    signature: RequestSignature,
    replay: ReplayGuard,
    directory: StaffDirectory,
    permissions: RolePermissions,
    private val licenses: LicenseService,
    private val subusers: SubuserService,
    private val catalog: ProductCatalog,
    rejections: RejectionAudit,
    guard: ApiRateGuard,
) : HttpRoutes {
    private sealed interface Reply {
        data class Ok(val body: JsonObject) : Reply

        data class Refused(val error: ApiError) : Reply
    }

    private val logger = LoggerFactory.getLogger(LicenseAdminRoutes::class.java)
    private val authorizer = StaffAuthorizer(ServiceAuth(signature, replay, guard), directory, permissions, rejections)

    override fun Route.install() {
        post(ApiEndpoint.GRANT_LICENSE.path) {
            serve(call, ApiEndpoint.GRANT_LICENSE, setOf(DURATION)) { actor, body ->
                val reason = body.reason()
                val duration = body.optionalString(DURATION)?.let { duration(it) }
                val holder = PathParams.id(call, USER_ID)
                val product = product(call) ?: return@serve Reply.Refused(ApiError.NOT_FOUND)
                license(licenses.grant(actor, reason, product.id, holder, duration), product)
            }
        }
        post(ApiEndpoint.REVOKE_LICENSE.path) {
            serve(call, ApiEndpoint.REVOKE_LICENSE, emptySet()) { actor, body ->
                val reason = body.reason()
                val holder = PathParams.id(call, USER_ID)
                val product = product(call) ?: return@serve Reply.Refused(ApiError.NOT_FOUND)
                license(licenses.revoke(actor, reason, product.id, holder), product)
            }
        }
        post(ApiEndpoint.EXTEND_LICENSE.path) {
            serve(call, ApiEndpoint.EXTEND_LICENSE, setOf(DURATION)) { actor, body ->
                val reason = body.reason()
                val duration = duration(body.string(DURATION))
                val holder = PathParams.id(call, USER_ID)
                val product = product(call) ?: return@serve Reply.Refused(ApiError.NOT_FOUND)
                license(licenses.extend(actor, reason, product.id, holder, duration), product)
            }
        }
        delete(ApiEndpoint.REMOVE_SUBUSER.path) {
            serve(call, ApiEndpoint.REMOVE_SUBUSER, emptySet()) { actor, body ->
                val reason = body.reason()
                val holder = PathParams.id(call, USER_ID)
                val subuser = PathParams.id(call, SUBUSER_ID)
                val product = product(call) ?: return@serve Reply.Refused(ApiError.NOT_FOUND)
                when (val result = subusers.removeAsStaff(actor, reason, holder, product.id, subuser)) {
                    is StaffRemoveResult.Removed -> Reply.Ok(StaffJson.removed(result.hadAccess))
                    StaffRemoveResult.NotSubuser -> Reply.Refused(ApiError.NOT_SUBUSER)
                    StaffRemoveResult.OwnLicense -> Reply.Refused(ApiError.SELF_ACTION)
                }
            }
        }
    }

    private suspend fun serve(
        call: ApplicationCall,
        endpoint: ApiEndpoint,
        allowed: Set<String>,
        write: suspend (Actor.Staff, WriteBody) -> Reply,
    ) {
        if (!authorizer.admit(call, endpoint, StaffAuthorizer.Access.WRITE)) return
        val bytes = authorizer.body(call, endpoint, StaffAuthorizer.Access.WRITE) ?: return
        val actor = authorizer.authorize(call, endpoint, bytes, Permission.LICENSES_MANAGE, StaffAuthorizer.Access.WRITE)?.actor ?: return
        try {
            when (val reply = write(actor, WriteBody.parse(bytes, allowed))) {
                is Reply.Ok -> {
                    call.response.header(HttpHeaders.CacheControl, "no-store")
                    call.respondText(reply.body.toString(), ContentType.Application.Json, HttpStatusCode.OK)
                }
                is Reply.Refused -> reply.error.respond(call)
            }
        } catch (invalid: WriteBody.Invalid) {
            invalid.error.respond(call, invalid.field)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger.error("A license write over the API failed for staff member {}", actor.discordUserId, failure)
            ApiError.INTERNAL.respond(call)
        }
    }

    private suspend fun product(call: RoutingCall): Product? = catalog.admin(PathParams.slug(call, SLUG))

    private fun duration(raw: String): Duration = DurationInput.parse(raw) ?: throw WriteBody.Invalid(ApiError.INVALID_FIELD, DURATION)

    private fun license(result: LicenseResult, product: Product): Reply = when (result) {
        is LicenseResult.Granted -> Reply.Ok(StaffJson.granted(result.license, UserProfile.ProductRef(product.id, product.slug, product.name)))
        is LicenseResult.Revoked -> Reply.Ok(StaffJson.revoked(result.licenses, result.subusersEnded))
        is LicenseResult.Extended -> Reply.Ok(StaffJson.extended(result.licenseId, result.expiresAt))
        LicenseResult.UnknownProduct -> Reply.Refused(ApiError.NOT_FOUND)
        LicenseResult.AlreadyGranting -> Reply.Refused(ApiError.ALREADY_GRANTING)
        LicenseResult.NothingToRevoke -> Reply.Refused(ApiError.NOTHING_TO_REVOKE)
        LicenseResult.NoLicense -> Reply.Refused(ApiError.NO_LICENSE)
        LicenseResult.NoExpiry -> Reply.Refused(ApiError.NO_EXPIRY)
        LicenseResult.SelfAction -> Reply.Refused(ApiError.SELF_ACTION)
    }

    private companion object {
        const val USER_ID = "userId"
        const val SUBUSER_ID = "subuserId"
        const val SLUG = "slug"
        const val DURATION = "duration"
    }
}
