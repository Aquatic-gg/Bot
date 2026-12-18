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
import gg.aquatic.bot.command.DurationInput
import gg.aquatic.bot.http.HttpRoutes
import gg.aquatic.bot.lookup.UserLookup
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.product.ProductRules
import gg.aquatic.bot.product.Validation
import gg.aquatic.bot.punishment.MemberStandings
import gg.aquatic.bot.punishment.PaymentRef
import gg.aquatic.bot.punishment.PunishRefusal
import gg.aquatic.bot.punishment.PunishResult
import gg.aquatic.bot.punishment.PunishmentRequest
import gg.aquatic.bot.punishment.PunishmentService
import gg.aquatic.bot.punishment.PunishmentType
import gg.aquatic.bot.punishment.StandingLookup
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
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import org.slf4j.LoggerFactory

/**
 * Listing, imposing and lifting punishments for the website's admin tooling, through the same [PunishmentService] as
 * `/punish` and `/pardon`, so the rules are the commands' rules. A call is trusted only with a valid service signature and
 * the permission the route needs (`licenses.read` to list, `punishments.manage` to change) held in Discord right now. The
 * staff member's reason and identity reach the audit entry through the store.
 */
class PunishmentRoutes(
    signature: RequestSignature,
    replay: ReplayGuard,
    directory: StaffDirectory,
    permissions: RolePermissions,
    private val lookup: UserLookup,
    private val service: PunishmentService,
    private val standings: MemberStandings,
    private val catalog: ProductCatalog,
    private val rejections: RejectionAudit,
    guard: ApiRateGuard,
) : HttpRoutes {
    private sealed interface Reply {
        data class Ok(val body: JsonObject) : Reply

        data class Refused(val error: ApiError, val field: String? = null) : Reply
    }

    private val logger = LoggerFactory.getLogger(PunishmentRoutes::class.java)
    private val authorizer = StaffAuthorizer(ServiceAuth(signature, replay, guard), directory, permissions, rejections)

    override fun Route.install() {
        get(ApiEndpoint.LIST_PUNISHMENTS.path) {
            val endpoint = ApiEndpoint.LIST_PUNISHMENTS
            serve(call, endpoint, Permission.LICENSES_READ, StaffAuthorizer.Access.READ, hasBody = false) { caller, _ ->
                val history = lookup.punishments(caller.actor, caller.roleIds, PathParams.id(call, USER_ID), endpoint.path)
                Reply.Ok(StaffJson.punishmentHistory(history))
            }
        }
        post(ApiEndpoint.PUNISH.path) {
            val endpoint = ApiEndpoint.PUNISH
            serve(call, endpoint, Permission.PUNISHMENTS_MANAGE, StaffAuthorizer.Access.WRITE, hasBody = true) { caller, bytes ->
                punish(call, endpoint, caller, WriteBody.parse(bytes, PUNISH_FIELDS))
            }
        }
        post(ApiEndpoint.PARDON_PUNISHMENT.path) {
            serve(call, ApiEndpoint.PARDON_PUNISHMENT, Permission.PUNISHMENTS_MANAGE, StaffAuthorizer.Access.WRITE, hasBody = true) { caller, bytes ->
                val reason = WriteBody.parse(bytes, PARDON_FIELDS).reason()
                val punishmentId = PathParams.id(call, PUNISHMENT_ID)
                stored(service.pardon(caller.actor, reason, punishmentId))
            }
        }
    }

    private suspend fun serve(
        call: ApplicationCall,
        endpoint: ApiEndpoint,
        permission: Permission,
        access: StaffAuthorizer.Access,
        hasBody: Boolean,
        handle: suspend (StaffCaller, ByteArray) -> Reply,
    ) {
        if (!authorizer.admit(call, endpoint, access)) return
        val bytes = if (hasBody) authorizer.body(call, endpoint, access) ?: return else NO_BODY
        val caller = authorizer.authorize(call, endpoint, bytes, permission, access) ?: return
        try {
            when (val reply = handle(caller, bytes)) {
                is Reply.Ok -> {
                    call.response.header(HttpHeaders.CacheControl, "no-store")
                    call.respondText(reply.body.toString(), ContentType.Application.Json, HttpStatusCode.OK)
                }
                is Reply.Refused -> reply.error.respond(call, reply.field)
            }
        } catch (invalid: WriteBody.Invalid) {
            invalid.error.respond(call, invalid.field)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger.error("A punishment call over the API failed for staff member {}", caller.actor.discordUserId, failure)
            ApiError.INTERNAL.respond(call)
        }
    }

    private suspend fun punish(call: RoutingCall, endpoint: ApiEndpoint, caller: StaffCaller, body: WriteBody): Reply {
        val reason = body.reason()
        val type = body.string(TYPE).let { name -> PunishmentType.entries.firstOrNull { it.name == name } }
            ?: throw WriteBody.Invalid(ApiError.INVALID_FIELD, TYPE)
        val duration = body.optionalString(DURATION)?.let { DurationInput.parse(it) ?: throw WriteBody.Invalid(ApiError.INVALID_FIELD, DURATION) }
        val payment = payment(body, type)
        val slug = body.optionalString(PRODUCT)?.let { raw ->
            when (val checked = ProductRules.slug(raw.trim())) {
                is Validation.Valid -> checked.value
                is Validation.Invalid -> throw WriteBody.Invalid(ApiError.INVALID_FIELD, PRODUCT)
            }
        }
        val userId = PathParams.id(call, USER_ID)
        val product = slug?.let { catalog.admin(it) ?: return Reply.Refused(ApiError.NOT_FOUND) }
        val standing = when (val found = standings.of(caller.actor.discordUserId, userId)) {
            is StandingLookup.Found -> found.standing
            StandingLookup.UnknownUser -> return Reply.Refused(ApiError.NOT_FOUND)
            StandingLookup.InvokerGone -> {
                rejections.denied(endpoint.path, caller.actor.discordUserId, "not_staff")
                return Reply.Refused(ApiError.FORBIDDEN)
            }
            StandingLookup.Unavailable -> return Reply.Refused(ApiError.DISCORD_UNAVAILABLE)
        }
        val request = PunishmentRequest(userId, type, product?.id, duration, payment)
        return when (val outcome = service.punish(caller.actor, reason, request, standing)) {
            is PunishmentService.Outcome.Refused -> refusal(outcome.refusal)
            is PunishmentService.Outcome.Stored -> stored(outcome)
        }
    }

    private fun payment(body: WriteBody, type: PunishmentType): PaymentRef? {
        val marketplace = body.optionalString(MARKETPLACE)
        val reference = body.optionalString(PAYMENT_REF)
        if (marketplace == null && reference == null) return null
        if (type != PunishmentType.BLACKLIST) throw WriteBody.Invalid(ApiError.INVALID_FIELD, if (marketplace != null) MARKETPLACE else PAYMENT_REF)
        if (marketplace == null) throw WriteBody.Invalid(ApiError.INVALID_FIELD, MARKETPLACE)
        if (reference == null) throw WriteBody.Invalid(ApiError.INVALID_FIELD, PAYMENT_REF)
        val market = Marketplace.entries.firstOrNull { it.name == marketplace } ?: throw WriteBody.Invalid(ApiError.INVALID_FIELD, MARKETPLACE)
        return PaymentRef.parse(market, reference) ?: throw WriteBody.Invalid(ApiError.INVALID_FIELD, PAYMENT_REF)
    }

    private fun refusal(refusal: PunishRefusal): Reply = when (refusal) {
        PunishRefusal.SELF -> Reply.Refused(ApiError.SELF_ACTION)
        PunishRefusal.BOT, PunishRefusal.ADMINISTRATOR, PunishRefusal.STAFF_NEEDS_ADMIN -> Reply.Refused(ApiError.PROTECTED_MEMBER)
        PunishRefusal.MUTE_NEEDS_DURATION, PunishRefusal.MUTE_TOO_LONG -> Reply.Refused(ApiError.INVALID_FIELD, DURATION)
        PunishRefusal.MUTE_NOT_IN_GUILD -> Reply.Refused(ApiError.NOT_IN_GUILD)
        PunishRefusal.MUTE_INVOKER_RANK, PunishRefusal.MUTE_BOT_RANK -> Reply.Refused(ApiError.OUTRANKED)
    }

    private fun stored(outcome: PunishmentService.Outcome.Stored): Reply = when (val result = outcome.result) {
        is PunishResult.Created -> Reply.Ok(StaffJson.punished(result.punishment, result.subusers, outcome.discord))
        is PunishResult.Pardoned -> Reply.Ok(StaffJson.punished(result.punishment, result.subusers, outcome.discord))
        is PunishResult.AlreadyActive -> Reply.Refused(ApiError.ALREADY_ACTIVE)
        is PunishResult.PaymentAdded -> Reply.Ok(StaffJson.paymentAdded(result.punishmentId))
        PunishResult.PaymentKnown -> Reply.Refused(ApiError.NOTHING_TO_CHANGE)
        PunishResult.UnknownProduct, PunishResult.NotFound -> Reply.Refused(ApiError.NOT_FOUND)
        PunishResult.NotActive -> Reply.Refused(ApiError.NOT_ACTIVE)
        PunishResult.SelfPardon -> Reply.Refused(ApiError.SELF_ACTION)
    }

    internal companion object {
        private const val USER_ID = "userId"
        private const val PUNISHMENT_ID = "punishmentId"
        private const val TYPE = "type"
        private const val PRODUCT = "product"
        private const val DURATION = "duration"
        private const val MARKETPLACE = "marketplace"
        private const val PAYMENT_REF = "paymentRef"
        private val NO_BODY = ByteArray(0)

        /** The body fields the punish route reads besides the reason; the contract test holds the spec to them. */
        val PUNISH_FIELDS = setOf(TYPE, PRODUCT, DURATION, MARKETPLACE, PAYMENT_REF)

        /** A pardon reads the reason only. */
        val PARDON_FIELDS = emptySet<String>()
    }
}
