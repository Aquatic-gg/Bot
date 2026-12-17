package gg.aquatic.bot.verify

import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.config.BuiltByBitOAuth
import gg.aquatic.bot.http.HttpRoutes
import gg.aquatic.bot.privacy.MemberOperations
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.queryString
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.coroutines.CancellationException
import java.time.Clock

internal class ConnectRoutes(
    private val operations: MemberOperations,
    private val clock: Clock,
    private val guard: ApiRateGuard,
    private val complete: suspend (Long, Long, String) -> ConnectionResult,
) : HttpRoutes {
    override fun Route.install() {
        get(BuiltByBitOAuth.CALLBACK) {
            call.response.header("Cache-Control", "no-store")
            call.response.header("Referrer-Policy", "no-referrer")
            val result = try {
                if (guard.allowClient(call)) callback(call) else ConnectionResult.RATE_LIMITED
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Transport and parser exceptions can contain the code or remote identity.
                ConnectionResult.FAILED
            }
            when (result) {
                ConnectionResult.RATE_LIMITED -> {
                    call.response.header("Retry-After", "60")
                    call.respondText(
                        "Too many requests. Wait one minute, then run /verify purchase in Discord for a new link.",
                        status = HttpStatusCode.TooManyRequests,
                    )
                }
                ConnectionResult.VERIFIED -> call.respondText("Verified. Return to Discord to use your access.")
                ConnectionResult.NO_LICENSE -> call.respondText(
                    "Account verified, but no active license was found for this server. " +
                        "Retry /verify purchase after your purchase activates or use /verify manual for staff help.",
                )
                ConnectionResult.FAILED -> call.respondText(
                    "Verification failed or expired. Link the same Discord account on BuiltByBit, then retry /verify purchase " +
                        "in Discord in a few minutes or use /verify manual for staff help.",
                    status = HttpStatusCode.BadRequest,
                )
            }
        }
    }

    private suspend fun callback(call: ApplicationCall): ConnectionResult {
        if (call.request.queryString().length > 4096) return ConnectionResult.FAILED
        val params = call.request.queryParameters
        val state = params.getAll("state")?.singleOrNull()?.takeIf(STATE::matches) ?: return ConnectionResult.FAILED
        // Erasure must not fit between taking the state and registering the lookup.
        val (pending, operation) = synchronized(operations) {
            val connection = operations.connections.consume(state, clock.instant()) ?: return ConnectionResult.FAILED
            connection to (operations.enter(connection.member) ?: return ConnectionResult.FAILED)
        }
        return operation.use {
            if (!guard.allowTotal()) return ConnectionResult.RATE_LIMITED
            val code = params.getAll("code")?.singleOrNull()?.takeIf(CODE::matches) ?: return ConnectionResult.FAILED
            if (params.names() != setOf("state", "code")) return ConnectionResult.FAILED
            complete(pending.guild, pending.member, code)
        }
    }

    private companion object {
        val STATE = Regex("[A-Za-z0-9_-]{43}")
        val CODE = Regex("[!-~]{1,1024}")
    }
}
