package gg.aquatic.bot.faq

import kotlin.test.Test
import kotlin.test.assertEquals

class FaqSearchTest {
    private fun entry(id: String, question: String, product: String = "general") = FaqEntry(id, product, question, "Answer")

    private fun names(entries: List<FaqEntry>, product: String?, query: String) =
        FaqSearch.choices(entries, product, query).map { it.name }

    @Test
    fun `a product filter excludes other products`() {
        val entries = listOf(entry("aaa", "Install?", "crates"), entry("bbb", "Install?", "waves"))
        assertEquals(listOf("aaa"), FaqSearch.choices(entries, "crates", "inst").map { it.asString })
    }

    @Test
    fun `an empty query orders by product then question`() {
        val entries = listOf(entry("c-1", "Zed", "waves"), entry("c-2", "Beta", "crates"), entry("c-3", "Alpha", "crates"))
        assertEquals(listOf("Alpha", "Beta", "Zed"), names(entries, null, "  "))
    }

    @Test
    fun `at most 25 choices come back`() {
        val entries = (10..39).map { entry("entry-$it", "Question $it") }
        assertEquals(25, FaqSearch.choices(entries, null, "").size)
        assertEquals(25, FaqSearch.choices(entries, null, "question").size)
    }

    @Test
    fun `a regex-like query matches literally`() {
        val entries = listOf(entry("aaa", "What does .*( mean?"), entry("bbb", "Other"))
        assertEquals(listOf("What does .*( mean?"), names(entries, null, ".*("))
        assertEquals(emptyList(), names(entries, null, "[a-z]+"))
    }

    @Test
    fun `prefix ranks before word start before contains before id`() {
        val entries = listOf(
            entry("by-id-only", "Unrelated"),
            entry("aaa", "Reinstall it"),
            entry("bbb", "How to install"),
            entry("ccc", "Install it"),
        )
        assertEquals(listOf("Install it", "How to install", "Reinstall it"), names(entries, null, "install"))
        assertEquals(listOf("Unrelated"), names(entries, null, "by-id"))
    }

    @Test
    fun `the choice value is the id`() {
        assertEquals(listOf("aaa"), FaqSearch.choices(listOf(entry("aaa", "Q")), null, "q").map { it.asString })
    }

    @Test
    fun `a query longer than 100 characters is cut`() {
        val question = "q" + "x".repeat(99)
        assertEquals(listOf(question), names(listOf(entry("aaa", question)), null, "  " + question + "zzz"))
    }
}
