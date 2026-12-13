package gg.aquatic.bot.faq

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FaqCatalogTest {
    private fun entry(question: String) = "---\nproduct: general\nquestion: $question\n---\nAnswer".toByteArray()

    private fun reader(files: Map<String, ByteArray>, index: String? = files.keys.joinToString("\n")): (String) -> ByteArray? = { name ->
        if (name == "index.txt") index?.toByteArray() else files[name]
    }

    @Test
    fun `one bad file does not stop the others`() {
        val load = FaqCatalog.load(reader(mapOf("one-entry.md" to entry("One?"), "bad-entry.md" to "nothing".toByteArray(), "two-entry.md" to entry("Two?"))))
        assertEquals(listOf("one-entry", "two-entry"), load.catalog.entries.map { it.id })
        assertEquals(listOf("bad-entry.md"), load.problems.map { it.file })
    }

    @Test
    fun `a name listed twice is reported and the first is kept`() {
        val files = mapOf("one-entry.md" to entry("First?"))
        val load = FaqCatalog.load(reader(files, index = "one-entry.md\nONE-ENTRY.md\none-entry.md\n"))
        assertEquals(listOf("First?"), load.catalog.entries.map { it.question })
        assertEquals(listOf("ONE-ENTRY.md", "one-entry.md"), load.problems.map { it.file })
    }

    @Test
    fun `a missing index gives an empty catalog and a problem`() {
        val load = FaqCatalog.load(reader(emptyMap(), index = null))
        assertEquals(emptyList(), load.catalog.entries)
        assertEquals(listOf("index.txt"), load.problems.map { it.file })
    }

    @Test
    fun `a listed file that is missing and a path in the index are problems`() {
        val load = FaqCatalog.load(reader(mapOf("one-entry.md" to entry("One?")), index = "one-entry.md\ngone-entry.md\n../secret.md\nsub/x.md\n"))
        assertEquals(listOf("one-entry"), load.catalog.entries.map { it.id })
        assertEquals(listOf("gone-entry.md", "../secret.md", "sub/x.md"), load.problems.map { it.file })
    }

    @Test
    fun `find returns an entry by exact id only`() {
        val catalog = FaqCatalog.load(reader(mapOf("one-entry.md" to entry("One?")))).catalog
        assertEquals("One?", catalog.find("one-entry")?.question)
        assertNull(catalog.find("one"))
        assertNull(catalog.find("ONE-ENTRY"))
        assertEquals(listOf("general"), catalog.products())
    }
}
