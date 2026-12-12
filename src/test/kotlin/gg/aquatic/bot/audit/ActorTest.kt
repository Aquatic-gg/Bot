package gg.aquatic.bot.audit

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ActorTest {
    @Test
    fun `system sources of 2 to 40 allowed characters are accepted`() {
        for (source in listOf("ab", "a1", "license:expiry", "bot-7", "a" + "b".repeat(39))) {
            assertEquals(source, Actor.System(source).source)
        }
    }

    @Test
    fun `malformed system sources are refused`() {
        for (source in listOf("", "a", "A1", "1abc", "-abc", ":abc", "has space", "under_score", "a" + "b".repeat(40), "new\nline")) {
            assertFailsWith<IllegalArgumentException>("source '$source'") { Actor.System(source) }
        }
    }
}
