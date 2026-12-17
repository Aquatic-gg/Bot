package gg.aquatic.bot.api

import gg.aquatic.bot.http.RateLimiter
import gg.aquatic.bot.http.ClientAddress
import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import java.time.Clock

/**
 * Per-client and total request limit of one API area; a refused call is answered with 429 here. The two limits can be
 * taken apart: [admitClient] counts any caller, [admitTotal] is for calls that already proved who they are, so that
 * unauthenticated traffic can exhaust its own client budget but never the one shared by everybody.
 */
class ApiRateGuard(
    clock: Clock,
    private val trustProxy: Boolean,
    perClient: Int,
    total: Int,
) {
    private val clients = RateLimiter(clock, perKeyLimit = perClient, globalLimit = Int.MAX_VALUE)
    private val everyone = RateLimiter(clock, perKeyLimit = total, globalLimit = total)

    /** True when the call may go on; false after the 429 has been sent. */
    suspend fun admit(call: ApplicationCall): Boolean = admitClient(call) && admitTotal(call)

    /** The per-client limit only. */
    suspend fun admitClient(call: ApplicationCall): Boolean = respondUnless(allowClient(call), call)

    /** The limit shared by all clients only. */
    suspend fun admitTotal(call: ApplicationCall): Boolean = respondUnless(allowTotal(), call)

    internal fun allowClient(call: ApplicationCall) = clients.allow(ClientAddress.of(call, trustProxy))

    internal fun allowTotal() = everyone.allow(TOTAL_KEY)

    private suspend fun respondUnless(allowed: Boolean, call: ApplicationCall): Boolean {
        if (allowed) return true
        call.response.header(HttpHeaders.RetryAfter, RETRY_AFTER_SECONDS)
        ApiError.RATE_LIMITED.respond(call)
        return false
    }

    companion object {
        const val READ_PER_CLIENT = 120
        const val READ_TOTAL = 3000
        const val WRITE_PER_CLIENT = 30
        const val WRITE_TOTAL = 300
        private const val RETRY_AFTER_SECONDS = "60"
        private const val TOTAL_KEY = "all"
    }
}
