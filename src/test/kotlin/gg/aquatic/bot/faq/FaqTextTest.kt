package gg.aquatic.bot.faq

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FaqTextTest {
    @Test
    fun `an answer mentions nobody and stays under the message limit`() {
        val entry = FaqEntry("some-entry", "general", "*".repeat(100), "a".repeat(1700))
        val data = FaqText.answer(entry)
        assertEquals(emptySet(), data.allowedMentions)
        assertTrue(data.content.length <= 2000)
        assertTrue(data.content.endsWith(entry.answer))
    }
}
