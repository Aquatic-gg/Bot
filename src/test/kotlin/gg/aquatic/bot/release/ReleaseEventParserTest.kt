package gg.aquatic.bot.release

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ReleaseEventParserTest {
    private fun parse(json: String) = ReleaseEventParser.parse(json.toByteArray())

    @Test
    fun `a release payload is read into its fields`() {
        val event = parse(ReleasePayloads.release())

        assertEquals(
            ReleaseEvent(
                action = "published",
                repository = "aquatic-gg/crates",
                tag = "v1.2.0",
                name = "Spring update",
                body = "- faster opening\n- fixed a bug",
                url = "https://github.com/Aquatic-GG/Crates/releases/tag/v1.2.0",
                publishedAt = Instant.parse("2026-03-01T12:00:00Z"),
                draft = false,
                prerelease = false,
            ),
            event,
        )
    }

    @Test
    fun `a missing name and body become empty text`() {
        val event = parse(ReleasePayloads.release(name = null, body = null))

        assertNull(event?.name)
        assertEquals("", event?.body)
    }

    @Test
    fun `draft and prerelease flags are carried`() {
        assertEquals(true, parse(ReleasePayloads.release(draft = true))?.draft)
        assertEquals(true, parse(ReleasePayloads.release(prerelease = true))?.prerelease)
    }

    @Test
    fun `malformed payloads are null`() {
        val bad = listOf(
            "",
            "not json",
            "[]",
            """{"action":"published"}""",
            ReleasePayloads.release(tag = "../../etc"),
            ReleasePayloads.release(tag = "v".repeat(70)),
            ReleasePayloads.release(repo = "no-slash"),
            ReleasePayloads.release(url = "https://evil.example/Aquatic-GG/Crates/releases/tag/v1"),
            ReleasePayloads.release(url = "https://github.com/other/repo/releases/tag/v1"),
            ReleasePayloads.release().replace("\"draft\":false", "\"draft\":\"no\""),
            ReleasePayloads.release().replace("2026-03-01T12:00:00Z", "yesterday"),
        )

        bad.forEach { assertNull(parse(it), it) }
    }
}
