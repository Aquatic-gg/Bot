package gg.aquatic.bot.marketplace.voxel

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.utils.io.readRemaining
import kotlinx.coroutines.CancellationException
import kotlinx.io.readByteArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal class VoxelClient(
    private val key: String,
    private val http: HttpClient = HttpClient(CIO) {
        followRedirects = false
        install(HttpTimeout) {
            requestTimeoutMillis = 5000
            connectTimeoutMillis = 3000
            socketTimeoutMillis = 5000
        }
    },
) : AutoCloseable {
    suspend fun authorize(nonce: String): String? {
        val response = post("generateUserVerifyURL", "service" to SERVICE, "nonce" to nonce)
        val result = response?.get("result") as? JsonObject ?: return null
        val expected = "https://voxel.shop/account/verify-token?service=$SERVICE&nonce=$nonce&redirect="
        return expected.takeIf { result["url"] == JsonPrimitive(expected) }
    }

    suspend fun identify(nonce: String, token: String): String? {
        val response = post("verifyUser", "service" to SERVICE, "nonce" to nonce, "token" to token)
        val result = response?.get("result") as? JsonObject ?: return null
        return result.buyer()
    }

    suspend fun purchased(buyer: String, resource: String): Boolean? {
        val response = post("getResourceUserData", "api_key" to key, "user_id" to buyer, "resource_id" to resource)
            ?: return null
        val listing = response["resource"] as? JsonObject ?: return null
        if (response.buyer() != buyer || listing["id"] != JsonPrimitive(resource)) return null
        return when {
            listing["purchaseValid"] == JsonPrimitive(true) && listing["purchaseStatus"] == JsonPrimitive("Confirmed") -> true
            listing["purchaseValid"] == JsonPrimitive(false) && listing["purchaseStatus"] != JsonPrimitive("Confirmed") -> false
            else -> null
        }
    }

    private fun JsonObject.buyer(): String? {
        val user = get("user") as? JsonObject ?: return null
        val id = user["id"] as? JsonPrimitive ?: return null
        return id.content.takeIf { !id.isString && ID.matches(it) }
    }

    private suspend fun post(endpoint: String, vararg fields: Pair<String, String>): JsonObject? = try {
        http.preparePost("https://api.voxel.shop/v1/$endpoint/") {
            setBody(FormDataContent(Parameters.build {
                append("stringify", "0")
                for ((name, value) in fields) append(name, value)
            }))
        }.execute { response ->
            if (response.status != HttpStatusCode.OK) return@execute null
            val bytes = response.bodyAsChannel().readRemaining(65537L).readByteArray()
            if (bytes.size > 65536) return@execute null
            val body = Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)) as? JsonObject
            val envelope = body?.get("response") as? JsonObject
            envelope?.takeIf { it["success"] == JsonPrimitive(true) }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // Transport exceptions can include the submitted form. The caller reports a generic failure.
        null
    }

    override fun close() = http.close()

    companion object {
        private const val SERVICE = "gg.aquatic.Discord"
        val ID = Regex("[1-9][0-9]{0,9}")
    }
}
