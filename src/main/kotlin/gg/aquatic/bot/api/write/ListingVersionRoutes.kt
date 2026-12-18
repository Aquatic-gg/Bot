package gg.aquatic.bot.api.write

import gg.aquatic.bot.api.ApiEndpoint
import gg.aquatic.bot.api.ApiError
import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.api.service.RejectionAudit
import gg.aquatic.bot.api.service.ReplayGuard
import gg.aquatic.bot.api.service.RequestSignature
import gg.aquatic.bot.api.service.ServiceAuth
import gg.aquatic.bot.api.service.StaffAuthorizer
import gg.aquatic.bot.api.service.StaffCaller
import gg.aquatic.bot.http.HttpRoutes
import gg.aquatic.bot.marketplace.version.MarketplaceVersion
import gg.aquatic.bot.marketplace.version.MarketplaceVersionService
import gg.aquatic.bot.marketplace.version.RefreshResult
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.staff.Permission
import gg.aquatic.bot.staff.RolePermissions
import gg.aquatic.bot.staff.StaffDirectory
import gg.aquatic.bot.staff.audit.StaffAuditAction
import gg.aquatic.bot.staff.audit.StaffAuditEvent
import gg.aquatic.bot.staff.audit.StaffAuditOutcome
import gg.aquatic.bot.staff.audit.StaffAuditTrail
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.post
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * Asks a marketplace for the latest version of one listing now. Trusted only with a valid service signature and
 * `products.manage` held in Discord right now. Every listing can be refreshed once per [COOLDOWN]; a call inside it is
 * answered before any marketplace is asked, so staff cannot spend the marketplace's rate limit. The refresh is recorded as a
 * staff access; a failing trail never changes the answer.
 */
class ListingVersionRoutes(
    signature: RequestSignature,
    replay: ReplayGuard,
    directory: StaffDirectory,
    permissions: RolePermissions,
    private val versions: MarketplaceVersionService?,
    private val trail: StaffAuditTrail,
    rejections: RejectionAudit,
    guard: ApiRateGuard,
    private val clock: Clock = Clock.systemUTC(),
) : HttpRoutes {
    private val logger = LoggerFactory.getLogger(ListingVersionRoutes::class.java)
    private val authorizer = StaffAuthorizer(ServiceAuth(signature, replay, guard), directory, permissions, rejections)
    private val lastRefresh = ConcurrentHashMap<Pair<String, Marketplace>, Instant>()

    override fun Route.install() {
        post(ApiEndpoint.REFRESH_LISTING_VERSION.path) { serve(call) }
    }

    private suspend fun serve(call: RoutingCall) {
        val endpoint = ApiEndpoint.REFRESH_LISTING_VERSION
        if (!authorizer.admit(call, endpoint, StaffAuthorizer.Access.WRITE)) return
        val bytes = authorizer.body(call, endpoint, StaffAuthorizer.Access.WRITE) ?: return
        val caller = authorizer.authorize(call, endpoint, bytes, Permission.PRODUCTS_MANAGE, StaffAuthorizer.Access.WRITE) ?: return
        try {
            WriteBody.parse(bytes, emptySet())
            val slug = PathParams.slug(call, SLUG)
            val marketplace = PathParams.marketplace(call, MARKETPLACE)
            val service = versions ?: return ApiError.UNAVAILABLE.respond(call)
            val key = slug to marketplace
            val reservedAt = clock.instant()
            val wait = reserve(key, reservedAt)
            if (wait != null) {
                call.response.header(HttpHeaders.RetryAfter, wait.toString())
                return ApiError.RATE_LIMITED.respond(call)
            }
            var kept = false
            try {
                when (val result = service.refresh(slug, marketplace)) {
                    RefreshResult.UnknownProduct -> ApiError.NOT_FOUND.respond(call)
                    RefreshResult.NoListing -> ApiError.LISTING_MISSING.respond(call)
                    RefreshResult.Unavailable -> ApiError.UNAVAILABLE.respond(call)
                    RefreshResult.StoreFailed -> {
                        record(caller, slug, marketplace, RefreshResult.Done.Outcome.FAILED)
                        ApiError.INTERNAL.respond(call)
                    }
                    is RefreshResult.Done -> {
                        kept = true
                        record(caller, slug, marketplace, result.outcome)
                        call.response.header(HttpHeaders.CacheControl, "no-store")
                        call.respondText(answer(result).toString(), ContentType.Application.Json, HttpStatusCode.OK)
                    }
                }
            } finally {
                if (!kept) lastRefresh.remove(key, reservedAt)
            }
        } catch (invalid: WriteBody.Invalid) {
            invalid.error.respond(call, invalid.field)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger.error("A listing version refresh over the API failed for staff member {}", caller.actor.discordUserId, failure)
            ApiError.INTERNAL.respond(call)
        }
    }

    /**
     * Takes the listing's slot at [now] in one step, so two simultaneous calls cannot both pass; returns null when taken, else
     * the whole seconds to wait. A slot whose refresh did not complete is released by the caller. Entries past the cooldown
     * are dropped, so the map stays small.
     */
    private fun reserve(key: Pair<String, Marketplace>, now: Instant): Long? {
        lastRefresh.values.removeIf { Duration.between(it, now) >= COOLDOWN }
        var wait: Long? = null
        lastRefresh.compute(key) { _, last ->
            val left = last?.let { COOLDOWN - Duration.between(it, now) }
            if (left != null && !left.isNegative && !left.isZero) {
                wait = (left.toMillis() + MILLIS - 1) / MILLIS
                last
            } else {
                now
            }
        }
        return wait
    }

    private suspend fun record(caller: StaffCaller, slug: String, marketplace: Marketplace, outcome: RefreshResult.Done.Outcome) {
        try {
            trail.record(
                StaffAuditEvent.of(
                    clock.instant(), caller.actor.discordUserId, caller.roleIds, StaffAuditAction.LISTING_VERSION_REFRESH,
                    StaffAuditOutcome.SUCCEEDED, ApiEndpoint.REFRESH_LISTING_VERSION.path,
                    detail = "$slug:${marketplace.name.lowercase()}:${outcome.name.lowercase()}",
                ),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger.warn("The staff access {} by {} could not be recorded", StaffAuditAction.LISTING_VERSION_REFRESH.key, caller.actor.discordUserId, failure)
        }
    }

    private fun answer(result: RefreshResult.Done): JsonObject = JsonObject(
        linkedMapOf(
            "outcome" to JsonPrimitive(result.outcome.name.lowercase()),
            "marketplaceVersion" to (result.version?.let(::state) ?: JsonNull),
        ),
    )

    private fun state(version: MarketplaceVersion): JsonObject = JsonObject(
        linkedMapOf(
            "marketplace" to JsonPrimitive(version.marketplace.name.lowercase()),
            "version" to (version.version?.let(::JsonPrimitive) ?: JsonNull),
            "releasedAt" to (version.releasedAt?.let { JsonPrimitive(it.toString()) } ?: JsonNull),
            "checkedAt" to (version.checkedAt?.let { JsonPrimitive(it.toString()) } ?: JsonNull),
            "attemptedAt" to JsonPrimitive(version.attemptedAt.toString()),
            "failure" to (version.failure?.let(::JsonPrimitive) ?: JsonNull),
        ),
    )

    companion object {
        val COOLDOWN: Duration = Duration.ofSeconds(60)
        private const val SLUG = "slug"
        private const val MARKETPLACE = "marketplace"
        private const val MILLIS = 1000L
    }
}
