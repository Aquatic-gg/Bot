package gg.aquatic.bot.api.staff

import gg.aquatic.bot.api.service.RequestSignature
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.server.testing.ApplicationTestBuilder

/** Sends calls signed like the website does, at the fixed second the test clocks stand on. */
internal object SignedCalls {
    const val STAFF = 123456789012345678L
    const val KEY = "site"
    val SECRET = "0123456789abcdef0123456789abcdef".toByteArray()

    suspend fun ApplicationTestBuilder.call(
        method: HttpMethod,
        path: String,
        body: String = "",
        actor: Long = STAFF,
        signed: Boolean = true,
        query: String = "",
    ): HttpResponse = client.request(path + query) {
        this.method = method
        setBody(body)
        header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
        if (signed) {
            header(RequestSignature.KEY_HEADER, KEY)
            header(RequestSignature.TIMESTAMP_HEADER, "1700000000")
            header(RequestSignature.ACTOR_HEADER, actor.toString())
            header(
                RequestSignature.SIGNATURE_HEADER,
                RequestSignature.sign(SECRET, "1700000000", method.value, path, actor.toString(), body.toByteArray()),
            )
        }
    }
}
