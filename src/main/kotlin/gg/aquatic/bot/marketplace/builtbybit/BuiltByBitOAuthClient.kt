package gg.aquatic.bot.marketplace.builtbybit

import gg.aquatic.bot.config.BuiltByBitOAuth
import gg.aquatic.bot.marketplace.ProviderResult
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.basicAuth
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.prepareGet
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.content.ByteArrayContent
import io.ktor.http.formUrlEncode
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

internal class BuiltByBitOAuthClient(
    private val config: BuiltByBitOAuth,
    private val http: HttpClient = HttpClient(CIO) {
        followRedirects = false
        install(HttpTimeout) {
            requestTimeoutMillis = 5000
            connectTimeoutMillis = 3000
            socketTimeoutMillis = 5000
        }
    },
) : AutoCloseable {
    class Identity(val buyer: Long)

    fun authorize(state: String): String {
        val query = Parameters.build {
            append("response_type", "code")
            append("client_id", config.clientId)
            append("redirect_uri", config.redirect)
            append("scope", "members.self")
            append("state", state)
        }
        return "https://builtbybit.com/account/external/authorize?" + query.formUrlEncode()
    }

    suspend fun identify(code: String, member: Long): ProviderResult<Identity> {
        val token = http.preparePost("https://api.builtbybit.com/oauth2/token") {
            basicAuth(config.clientId, config.secret)
            val form = Parameters.build {
                append("grant_type", "authorization_code")
                append("code", code)
                append("redirect_uri", config.redirect)
            }
            // BuiltByBit rejects the charset parameter added by Ktor's FormDataContent.
            setBody(ByteArrayContent(form.formUrlEncode().encodeToByteArray(), ContentType.Application.FormUrlEncoded))
        }.execute { it.json()?.string("access_token") } ?: return UNAVAILABLE
        if (token.length > 4096 || !TOKEN.matches(token)) return UNAVAILABLE
        val body = http.prepareGet("https://api.builtbybit.com/v2/members/self") {
            bearerAuth(token)
        }.execute { it.json() } ?: return UNAVAILABLE
        if (body.string("result") != "success") return UNAVAILABLE
        val data = body["data"] as? JsonObject ?: return UNAVAILABLE
        val self = data["self"] as? JsonObject ?: return UNAVAILABLE
        val id = self["user_id"] as? JsonPrimitive ?: return UNAVAILABLE
        if (id.isString) return UNAVAILABLE
        val buyer = id.longOrNull?.takeIf { it in 1..9999999999L } ?: return UNAVAILABLE
        if (self.string("discord_id") != member.toString()) return ProviderResult.InvalidClaim
        return ProviderResult.Ok(Identity(buyer))
    }

    private fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

    private suspend fun HttpResponse.json(): JsonObject? {
        if (status != HttpStatusCode.OK) return null
        val bytes = bodyAsChannel().readRemaining(MAX_BODY + 1).readByteArray()
        if (bytes.size > MAX_BODY) return null
        return Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)).jsonObject
    }

    override fun close() = http.close()

    private companion object {
        val UNAVAILABLE = ProviderResult.Failed("OAuth provider unavailable")
        const val MAX_BODY = 65536L
        val TOKEN = Regex("[A-Za-z0-9._~+/-]{1,4096}=*")
    }
}
