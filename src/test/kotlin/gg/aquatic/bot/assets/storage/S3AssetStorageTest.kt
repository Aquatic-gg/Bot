package gg.aquatic.bot.assets.storage

import gg.aquatic.bot.config.AssetStorageConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class S3AssetStorageTest {
    private val config = AssetStorageConfig("https://s3.example.org", "eu-1", "bucket", "AKID", "SECRET")
    private val clock = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC)
    private val content = ByteArray(1000) { (it % 251).toByte() }
    private val sha = SigV4.hex(MessageDigest.getInstance("SHA-256").digest(content))

    private fun storage(max: Long = 4096, handler: suspend MockRequestHandleScope.(HttpMethod) -> HttpResponseData?): Pair<S3AssetStorage, MutableList<HttpMethod>> {
        val seen = mutableListOf<HttpMethod>()
        val engine = MockEngine { request ->
            seen += request.method
            assertEquals("s3.example.org", request.url.host)
            handler(request.method) ?: respondError(HttpStatusCode.InternalServerError)
        }
        return S3AssetStorage(config, max, HttpClient(engine), clock) to seen
    }

    @Test
    fun `matching content verifies`() = runBlocking {
        val (storage, seen) = storage { respond(content) }
        assertEquals(StoredCheck.OK, storage.verify("assets/1/k", 1000, sha))
        assertEquals(listOf(HttpMethod.Get), seen)
    }

    @Test
    fun `different content is a mismatch and the object is deleted`() = runBlocking {
        val other = content.copyOf().also { it[0] = 99 }
        val (storage, seen) = storage { method -> if (method == HttpMethod.Get) respond(other) else respond("", HttpStatusCode.NoContent) }
        assertEquals(StoredCheck.MISMATCH, storage.verify("assets/1/k", 1000, sha))
        assertEquals(listOf(HttpMethod.Get, HttpMethod.Delete), seen)
    }

    @Test
    fun `one byte over the declared size is a mismatch and reading stops there`() = runBlocking {
        val huge = ByteArray(10_000)
        val (storage, seen) = storage(max = 1000) { method -> if (method == HttpMethod.Get) respond(huge) else respond("", HttpStatusCode.NoContent) }
        assertEquals(StoredCheck.MISMATCH, storage.verify("assets/1/k", 1000, sha))
        assertEquals(HttpMethod.Delete, seen.last())
    }

    @Test
    fun `missing and failing stores are told apart`() = runBlocking {
        assertEquals(StoredCheck.MISSING, storage { respondError(HttpStatusCode.NotFound) }.first.verify("assets/1/k", 1000, sha))
        assertEquals(StoredCheck.UNAVAILABLE, storage { respondError(HttpStatusCode.ServiceUnavailable) }.first.verify("assets/1/k", 1000, sha))
        assertEquals(StoredCheck.UNAVAILABLE, storage { throw IOException("down") }.first.verify("assets/1/k", 1000, sha))
    }

    @Test
    fun `delete treats a missing object as gone and a refusal as not gone`() = runBlocking {
        assertTrue(storage { respondError(HttpStatusCode.NotFound) }.first.delete("assets/1/k"))
        assertTrue(storage { respond("", HttpStatusCode.NoContent) }.first.delete("assets/1/k"))
        assertEquals(false, storage { respondError(HttpStatusCode.Forbidden) }.first.delete("assets/1/k"))
    }

    @Test
    fun `two download ids give different signatures and carry the binding`() {
        val (storage, _) = storage { null }
        val first = storage.downloadUrl("assets/1/k", "pack v1.zip", UUID.randomUUID(), Duration.ofMinutes(5))
        val second = storage.downloadUrl("assets/1/k", "pack v1.zip", UUID.randomUUID(), Duration.ofMinutes(5))
        assertNotEquals(first?.query?.substringAfter("X-Amz-Signature="), second?.query?.substringAfter("X-Amz-Signature="))
        assertTrue(first.toString().contains("x-aquatic-download="))
        assertTrue(first.toString().contains("response-content-disposition=attachment%3B%20filename%2A%3DUTF-8%27%27pack%2520v1.zip"))
        assertTrue(first.toString().contains("X-Amz-Expires=300"))
    }

    @Test
    fun `upload target signs content length and checksum and refuses bad input`() = runBlocking {
        val (storage, _) = storage { null }
        val target = storage.uploadTarget("assets/1/k", 1000, sha, "application/zip", Duration.ofMinutes(15))
        assertTrue(target != null && target.url.rawQuery.contains("X-Amz-SignedHeaders=content-length%3Bhost%3Bx-amz-checksum-sha256"))
        assertEquals(Instant.parse("2026-01-01T00:15:00Z"), target?.expiresAt)
        assertEquals(setOf("x-amz-checksum-sha256", "Content-Type"), target?.headers?.keys)
        assertNull(storage.uploadTarget("assets/1/k", 5000, sha, "application/zip", Duration.ofMinutes(15)))
        assertNull(storage.uploadTarget("assets/1/k", 1000, "XYZ", "application/zip", Duration.ofMinutes(15)))
    }

    @Test
    fun `virtual hosted style puts the bucket in the host`() {
        val engine = MockEngine { respond("") }
        val hosted = S3AssetStorage(config.copy(pathStyle = false), 10, HttpClient(engine), clock)
        val url = hosted.downloadUrl("assets/1/k", "a.zip", UUID.randomUUID(), Duration.ofMinutes(1))
        assertEquals("bucket.s3.example.org", url?.host)
        assertEquals("/assets/1/k", url?.path)
    }
}
