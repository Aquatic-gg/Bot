package gg.aquatic.bot.testkit

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.server.application.Application
import io.ktor.server.request.header
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** In-process stand-in for discord.com: the token endpoint and `users/@me`, with call counters. */
class FakeDiscord {
    @Volatile var tokenStatus: HttpStatusCode = HttpStatusCode.OK
    @Volatile var tokenBody: String = """{"access_token":"tok-1","token_type":"Bearer"}"""
    @Volatile var meStatus: HttpStatusCode = HttpStatusCode.OK
    @Volatile var meBody: String = """{"id":"123","username":"staff"}"""

    /** When set, the token endpoint answers 400 `invalid_grant` unless `code_verifier` hashes (S256) to this challenge. */
    @Volatile var requiredChallenge: String? = null

    val tokenCalls = AtomicInteger()
    val meCalls = AtomicInteger()
    val lastTokenForm = AtomicReference<Parameters?>(null)
    val lastAuthorization = AtomicReference<String?>(null)

    fun install(application: Application) {
        application.routing {
            post("/api/oauth2/token") {
                tokenCalls.incrementAndGet()
                val form = call.receiveParameters()
                lastTokenForm.set(form)
                val challenge = requiredChallenge
                if (challenge != null && s256(form["code_verifier"]) != challenge) {
                    call.respondText("""{"error":"invalid_grant"}""", ContentType.Application.Json, HttpStatusCode.BadRequest)
                } else {
                    call.respondText(tokenBody, ContentType.Application.Json, tokenStatus)
                }
            }
            get("/api/v10/users/@me") {
                meCalls.incrementAndGet()
                lastAuthorization.set(call.request.header("Authorization"))
                call.respondText(meBody, ContentType.Application.Json, meStatus)
            }
        }
    }

    private fun s256(verifier: String?): String? = verifier?.let {
        Base64.getUrlEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(it.toByteArray(Charsets.US_ASCII)))
    }
}
