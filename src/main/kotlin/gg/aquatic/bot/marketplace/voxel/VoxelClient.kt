package gg.aquatic.bot.marketplace.voxel

import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.stats.fetch.RetryAfter
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.utils.io.readBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.io.readByteArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference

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
    private val clock: Clock = Clock.systemUTC(),
) : AutoCloseable {
    private val pausedUntil = AtomicReference(Instant.MIN)

    suspend fun authorize(nonce: String): String? {
        if (!NONCE.matches(nonce)) return null
        val response = post("generateUserVerifyURL", "service" to SERVICE, "nonce" to nonce)
        val result = (response as? ProviderResult.Ok)?.value?.get("result") as? JsonObject ?: return null
        val url = (result["url"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        val prefix = "https://voxel.shop/account/verify-token?service=$SERVICE&nonce=$nonce&redirect=&tok="
        return url.takeIf { it.startsWith(prefix) && TOKEN.matches(it.substring(prefix.length)) }
    }

    suspend fun identify(nonce: String, token: String): ProviderResult<String> =
        post("verifyUser", "service" to SERVICE, "nonce" to nonce, "token" to token).decode {
            (it["result"] as? JsonObject)?.buyer()
        }

    suspend fun purchased(buyer: String, resource: String): ProviderResult<Unit> =
        post("getResourceUserData", "api_key" to key, "user_id" to buyer, "resource_id" to resource).decode { response ->
            val listing = response["resource"] as? JsonObject ?: return@decode null
            if (response.buyer() != buyer || listing["id"] != JsonPrimitive(resource)) return@decode null
            if (listing["purchaseValid"] != JsonPrimitive(true) || listing["purchaseStatus"] != JsonPrimitive("Confirmed")) return@decode null
            Unit
        }

    /** The latest update of [resource]. Public data: the request carries no API key. The answer must name [resource] itself. */
    suspend fun latestUpdate(resource: String): ProviderResult<VoxelUpdate> =
        post("getResourceInfo", "resource_id" to resource).decode { response ->
            val listing = response["resource"] as? JsonObject ?: return@decode null
            if ((listing["id"] as? JsonPrimitive)?.content != resource) return@decode null
            val latest = (listing["updates"] as? JsonObject)?.get("latest") as? JsonObject ?: return@decode null
            val version = (latest["version"] as? JsonPrimitive)?.content ?: return@decode null
            VoxelUpdate(version, (latest["time"] as? JsonPrimitive)?.content?.toLongOrNull())
        }

    private inline fun <T : Any> ProviderResult<JsonObject>.decode(read: (JsonObject) -> T?): ProviderResult<T> = when (this) {
        is ProviderResult.Ok -> read(value)?.let { ProviderResult.Ok(it) }
            ?: ProviderResult.Failed("Incomplete Voxel.shop record", unreadable = true)
        is ProviderResult.Failed -> this
        is ProviderResult.RateLimited -> this
        ProviderResult.InvalidClaim -> ProviderResult.InvalidClaim
    }

    private fun JsonObject.buyer(): String? {
        val user = get("user") as? JsonObject ?: return null
        val id = user["id"] as? JsonPrimitive ?: return null
        return id.content.takeIf { !id.isString && ID.matches(it) }
    }

    private suspend fun post(endpoint: String, vararg fields: Pair<String, String>): ProviderResult<JsonObject> {
        val now = clock.instant()
        val until = pausedUntil.get()
        if (until > now) return ProviderResult.RateLimited(Duration.between(now, until))
        return request(endpoint, fields)
    }

    private suspend fun request(endpoint: String, fields: Array<out Pair<String, String>>): ProviderResult<JsonObject> = try {
        http.preparePost("https://api.voxel.shop/v1/$endpoint/") {
            setBody(FormDataContent(Parameters.build {
                append("stringify", "0")
                for ((name, value) in fields) append(name, value)
            }))
        }.execute { response ->
            if (response.status == HttpStatusCode.TooManyRequests) {
                val now = clock.instant()
                val header = response.headers["Retry-After"]
                val seconds = header?.toLongOrNull() ?: RetryAfter.parse(header, now)?.inWholeSeconds
                val wait = seconds?.takeIf { it > 0 }?.coerceAtMost(86400) ?: 60L
                val until = pausedUntil.updateAndGet { previous -> maxOf(previous, now.plusSeconds(wait)) }
                return@execute ProviderResult.RateLimited(Duration.between(now, until))
            }
            if (response.status != HttpStatusCode.OK) return@execute unavailable()
            val bytes = response.bodyAsChannel().readBuffer(65537L).readByteArray()
            if (bytes.size > 65536) return@execute unavailable()
            val body = Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)) as? JsonObject
            val envelope = body?.get("response") as? JsonObject
            if (envelope?.get("success") == JsonPrimitive(true)) ProviderResult.Ok(envelope) else unavailable()
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // Transport exceptions can include the submitted form. The caller reports a generic failure.
        unavailable()
    }

    private fun unavailable() = ProviderResult.Failed("Voxel.shop request failed")

    override fun close() = http.close()

    companion object {
        private const val SERVICE = "gg.aquatic.Discord"
        private val NONCE = Regex("[a-f0-9]{32}")
        private val TOKEN = Regex("[A-Za-z0-9._~-]{1,1024}")
        val ID = Regex("[1-9][0-9]{0,9}")
    }
}
