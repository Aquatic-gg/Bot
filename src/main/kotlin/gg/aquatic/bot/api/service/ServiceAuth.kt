package gg.aquatic.bot.api.service

import gg.aquatic.bot.api.ApiEndpoint
import gg.aquatic.bot.api.ApiError
import gg.aquatic.bot.api.ApiRateGuard
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import org.slf4j.LoggerFactory

/**
 * Checks the service signature of a call: key, timestamp, signature, the shared total limit and the replay guard. What
 * the named staff member may do is up to the route.
 */
class ServiceAuth(
    private val signature: RequestSignature,
    private val replay: ReplayGuard,
    private val guard: ApiRateGuard,
) {
    private val logger = LoggerFactory.getLogger(ServiceAuth::class.java)

    /** The per-client limit, taken before the body is read; true when the call may go on, false after the 429 has been sent. */
    suspend fun admitClient(call: ApplicationCall): Boolean = guard.admitClient(call)

    /**
     * The Discord user id the call acts for, or null after the refusal has been answered. A call refused for its
     * signature or as a replay is reported through [rejected] with the route (never the caller's own path text) and a code.
     */
    suspend fun actor(
        call: ApplicationCall,
        endpoint: ApiEndpoint,
        body: ByteArray,
        rejected: suspend (path: String, code: String) -> Unit,
    ): Long? {
        val headers = call.request.headers
        val route = endpoint.path
        val actorHeader = headers[RequestSignature.ACTOR_HEADER]
        val actorId = actorHeader?.toLongOrNull()?.takeIf { it > 0 }
        val verdict = signature.verify(
            keyId = headers[RequestSignature.KEY_HEADER],
            timestamp = headers[RequestSignature.TIMESTAMP_HEADER],
            actor = actorHeader.takeIf { actorId != null },
            signature = headers[RequestSignature.SIGNATURE_HEADER],
            method = call.request.httpMethod.value,
            path = call.request.path(),
            body = body,
        )
        val valid = when (verdict) {
            is RequestSignature.Verdict.Rejected -> return unauthenticated(call, route, verdict.code, rejected)
            is RequestSignature.Verdict.Valid -> verdict
        }
        if (!guard.admitTotal(call)) {
            rejected(route, "rate_limited")
            return null
        }
        when (replay.admit(valid.signature)) {
            ReplayGuard.Outcome.REPLAY -> return unauthenticated(call, route, "replay", rejected)
            ReplayGuard.Outcome.FULL -> {
                logger.warn("The replay guard is full; signed calls are refused until signatures expire")
                ApiError.UNAVAILABLE.respond(call)
                return null
            }
            ReplayGuard.Outcome.FRESH -> Unit
        }
        return checkNotNull(actorId)
    }

    private suspend fun unauthenticated(
        call: ApplicationCall,
        route: String,
        code: String,
        rejected: suspend (String, String) -> Unit,
    ): Long? {
        rejected(route, code)
        ApiError.UNAUTHENTICATED.respond(call)
        return null
    }
}
