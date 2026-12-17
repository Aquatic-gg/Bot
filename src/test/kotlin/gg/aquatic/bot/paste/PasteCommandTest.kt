package gg.aquatic.bot.paste

import gg.aquatic.bot.analysis.AnalysisInput
import gg.aquatic.bot.analysis.source.TextFetcher
import gg.aquatic.bot.analysis.source.TextSource
import gg.aquatic.bot.privacy.MemberOperations
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.TestTimeSource

class PasteCommandTest {
    private val clock = TestTimeSource()
    private val drafts = PasteDrafts(clock)
    private val operations = MemberOperations()
    private val uploads = ConcurrentLinkedQueue<String>()
    private val file = TextSource.Attachment("test.log", 4, "https://cdn.discordapp.com/test.log")
    private val command = PasteCommand(1, operations, drafts, { AnalysisInput.of(it.name, "test".toByteArray()) }) {
        uploads.add(it)
        PasteResult.Published("example")
    }

    @Test
    fun `only the owner can publish once even under concurrent replay`() = runBlocking {
        val token = assertNotNull(command.prepare(2, file))
        command.decide(1, 3, "publish:$token")
        command.decide(3, 2, "publish:$token")
        command.decide(1, 2, "other:$token")
        command.decide(1, 2, "publish:other")
        assertTrue(uploads.isEmpty())
        val replies = List(50) { async(Dispatchers.Default) { command.decide(1, 2, "publish:$token") } }.awaitAll()
        assertEquals(1, replies.count { "https://pastes.dev/example" in it })
        assertEquals(listOf("test"), uploads.toList())
    }

    @Test
    fun `a rejected upload is distinguished from uncertain delivery and cannot be replayed`() = runBlocking {
        for ((result, expected) in listOf(
            PasteResult.RateLimited to "rate limits",
            PasteResult.Rejected to "rejected",
            PasteResult.Unconfirmed to "may already be public",
        )) {
            var attempts = 0
            val handler = PasteCommand(1, operations, drafts, { AnalysisInput.of(it.name, "test".toByteArray()) }) {
                attempts++
                result
            }
            val token = assertNotNull(handler.prepare(2, file))
            assertTrue(expected in handler.decide(1, 2, "publish:$token"))
            handler.decide(1, 2, "publish:$token")
            assertEquals(1, attempts)
        }
    }

    @Test
    fun `cancel expiry replacement erasure and shutdown revoke consent`() = runBlocking {
        val first = command.prepare(2, file)
        val second = command.prepare(2, file)
        command.decide(1, 2, "publish:$first")
        command.decide(1, 2, "cancel:$second")
        command.decide(1, 2, "publish:$second")
        val third = command.prepare(2, file)
        clock += kotlin.time.Duration.parse("120s")
        command.decide(1, 2, "publish:$third")
        val fourth = command.prepare(2, file)
        assertNotNull(operations.beginErasure(2)).use {
            assertNull(command.prepare(2, file))
            command.decide(1, 2, "publish:$fourth")
            drafts.erase(2)
        }
        command.decide(1, 2, "publish:$fourth")
        val last = command.prepare(2, file)
        drafts.close()
        command.decide(1, 2, "publish:$last")
        assertTrue(uploads.isEmpty())
    }

    @Test
    fun `ambiguous credentials never produce a draft`() = runBlocking {
        val samples = listOf(
            "token: |\n  first\n  second",
            "password: >- # folded\n\n  first\n  second",
            "credentials:\n  api_key: # nested\n    value: hidden",
            "token:\n- hidden",
            "\"token\": [\n\"hidden\"]",
            "password: \"first\nsecond\"",
            "password: first\n\n  second",
            "pass=first\\\nsecond",
            "token: &alias |2\n  hidden",
            "{\"pwd\"\n: \"example\"}",
            "{ \"PASS\"  \r\n \r\n\t: \"example\" }",
            "? 'key' # explicit YAML key\n: example",
            "? auth\n\n: example",
            "auth \t\n = example",
            "\" pwd \" \n : example",
        )
        for (sample in samples) {
            val bytes = sample.toByteArray()
            val handler = PasteCommand(1, operations, drafts, { AnalysisInput.of(it.name, bytes) }) {
                error("No publication expected")
            }
            assertNull(handler.prepare(2, file.copy(size = bytes.size.toLong())))
        }
    }

    @Test
    fun `download accepts complete text only and sanitizes before confirmation`() = runBlocking {
        var bytes = "ok\r\npassword: hidden\nuser@example.org\n127.0.0.1\n123456789012345678\nhttps://example.org".toByteArray()
        HttpClient(MockEngine { respond(bytes) }).use { client ->
            val fetcher = TextFetcher(client)
            try {
                suspend fun read() = PasteText.read(file.copy(size = bytes.size.toLong()), fetcher::fetchComplete)
                assertEquals("ok" + "\n[redacted]".repeat(5), read())
                assertNull(PasteText.read(file, fetcher::fetchComplete))
                for (value in listOf(" ", "a".repeat(2001), "a".repeat(200) + '\u0000', "-----BEGIN PRIVATE KEY-----")) {
                    bytes = value.toByteArray()
                    assertNull(read())
                }
                bytes = byteArrayOf(65, -1)
                assertNull(read())
                assertNull(PasteText.read(file.copy(name = "unsafe.yml")) { error("must skip") })
                assertNull(PasteText.read(file.copy(size = 131073)) { error("must skip") })
            } finally {
                fetcher.close()
            }
        }
    }
}
