package gg.aquatic.bot.analysis.source

import gg.aquatic.bot.analysis.AnalysisLimits
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondRedirect
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TextFetcherTest {
    private val requested = mutableListOf<String>()
    private var answer: suspend () -> ByteArray = { "line one\nline two".toByteArray() }
    private var status = HttpStatusCode.OK

    private val engine = MockEngine { request ->
        requested += request.url.toString()
        if (status == HttpStatusCode.Found) respondRedirect("https://evil.tld/elsewhere") else respond(answer(), status)
    }
    private val fetcher = TextFetcher(HttpClient(engine))

    private fun attachment(url: String, name: String = "latest.log") = TextSource.Attachment(name, 10, url)

    @Test
    fun `a YAML download preserves indentation and does not trust the reported size`() = runBlocking {
        val bytes = "parent:\n  enabled: true".toByteArray()
        val source = attachment("https://cdn.discordapp.com/attachments/1/config.yaml", "config.yaml").copy(size = bytes.size.toLong())
        answer = { bytes }
        assertEquals(listOf("parent:", "  enabled: true"), assertNotNull(fetcher.fetch(source)).lines)
        assertTrue(assertNotNull(fetcher.fetch(source.copy(size = 100))).truncated)
        val overLimit = ("x: 1\n".repeat(26_214) + "abc").toByteArray()
        answer = { overLimit }
        assertTrue(assertNotNull(fetcher.fetch(source.copy(size = overLimit.size.toLong()))).truncated)
    }

    @Test
    fun `a single overlong line marks the document incomplete`() = runBlocking {
        val source = TextSource.Pasted("x".repeat(2_001))
        assertTrue(assertNotNull(fetcher.fetch(source)).incomplete)
        assertFalse(assertNotNull(fetcher.fetch(TextSource.Pasted("x".repeat(2_000)))).incomplete)
    }

    @Test
    fun `a partial response is never validated as a complete YAML file`() = runBlocking {
        status = HttpStatusCode.PartialContent
        assertNull(fetcher.fetch(attachment("https://cdn.discordapp.com/attachments/1/a.yml", "a.yml")))
    }

    @Test
    fun `a misleading log filename cannot send YAML to the log analyzer`() = runBlocking {
        assertNull(fetcher.fetch(attachment("https://cdn.discordapp.com/attachments/1/a.yml")))
        assertTrue(requested.isEmpty())
    }

    @Test
    fun `an attachment on the discord cdn is read`() = runBlocking {
        val input = fetcher.fetch(attachment("https://cdn.discordapp.com/attachments/1/2/latest.log?ex=abc"))

        assertEquals(listOf("line one", "line two"), assertNotNull(input).lines)
        assertFalse(input.truncated)
    }

    @Test
    fun `an attachment that is not on the discord cdn over https as a text file is never asked`() = runBlocking {
        val refused = listOf(
            "https://evil.tld/latest.log",
            "https://cdn.discordapp.com.evil.tld/latest.log",
            "https://cdn.discordapp.com@evil.tld/latest.log",
            "http://cdn.discordapp.com/latest.log",
            "https://cdn.discordapp.com:8443/latest.log",
            "https://cdn.discordapp.com/attachments/1/2/payload.jar",
        )
        for (url in refused) assertNull(fetcher.fetch(attachment(url)), url)

        assertTrue(requested.isEmpty(), requested.toString())
    }

    @Test
    fun `a closed fetcher asks nobody and the client it was given stays open`() = runBlocking {
        val given = HttpClient(engine)
        val closing = TextFetcher(given)

        closing.close()
        runCatching { closing.fetch(attachment("https://cdn.discordapp.com/attachments/1/2/latest.log")) }

        assertTrue(requested.isEmpty(), requested.toString())
        assertTrue(given.isActive)
    }

    @Test
    fun `a mclo gs log is read from the raw endpoint`() = runBlocking {
        assertNotNull(fetcher.fetch(TextSource.Mclogs("Ab12")))

        assertEquals(listOf("https://api.mclo.gs/1/raw/Ab12"), requested)
    }

    @Test
    fun `a redirect gives nothing and its target is never asked`() = runBlocking {
        status = HttpStatusCode.Found

        assertNull(fetcher.fetch(TextSource.Mclogs("Ab12")))

        assertEquals(1, requested.size)
        assertFalse(requested.any { "evil.tld" in it })
    }

    @Test
    fun `an error status gives nothing`() = runBlocking {
        status = HttpStatusCode.NotFound

        assertNull(fetcher.fetch(TextSource.Mclogs("Ab12")))
    }

    @Test
    fun `a body over the cap is cut and flagged`() = runBlocking {
        answer = { ByteArray(AnalysisLimits.MAX_BYTES + 500) { 'a'.code.toByte() } }

        val input = assertNotNull(fetcher.fetch(TextSource.Mclogs("Ab12")))

        assertTrue(input.truncated)
    }

    @Test
    fun `binary content gives nothing`() = runBlocking {
        answer = { ByteArray(1000) }

        assertNull(fetcher.fetch(TextSource.Mclogs("Ab12")))
    }

    @Test
    fun `a source that never answers gives nothing after 5 seconds`() = runTest {
        answer = { awaitCancellation() }

        assertNull(fetcher.fetch(TextSource.Mclogs("Ab12")))

        assertEquals(5_000L, testScheduler.currentTime)
    }

    @Test
    fun `pasted text is analyzed without a request`() = runTest {
        val input = assertNotNull(fetcher.fetch(TextSource.Pasted("a\nb")))

        assertEquals(listOf("a", "b"), input.lines)
        assertTrue(requested.isEmpty())
    }
}
