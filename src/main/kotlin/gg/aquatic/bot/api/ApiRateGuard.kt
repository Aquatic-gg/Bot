package gg.aquatic.bot.api

import gg.aquatic.bot.panel.auth.LoginRateLimiter
import gg.aquatic.bot.panel.web.ClientAddress
import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import java.time.Clock

/** Per-client and total request limit of one API area; a refused call is answered with 429 here. */
class ApiRateGuard(
    clock: Clock,
    private val trustProxy: Boolean,
    perClient: Int,
    total: Int,
) {
    private val limiter = LoginRateLimiter(clock, perKeyLimit = perClient, globalLimit = total)

    /** True when the call may go on; false after the 429 has been sent. */
    suspend fun admit(call: ApplicationCall): Boolean {
        if (limiter.allow(ClientAddress.of(call, trustProxy))) return true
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
    }
}
