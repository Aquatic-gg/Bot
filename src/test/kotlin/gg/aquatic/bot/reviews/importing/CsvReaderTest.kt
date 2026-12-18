package gg.aquatic.bot.reviews.importing

import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class CsvReaderTest {
    private fun rows(csv: String) = assertIs<CsvParse.Rows>(CsvReader.read(csv)).rows.map { row ->
        row.fields.mapValues { (it.value as JsonPrimitive).content }
    }

    private fun problems(csv: String) = assertIs<CsvParse.Invalid>(CsvReader.read(csv)).problems

    @Test
    fun `quoted cells keep commas, doubled quotes and line breaks`() {
        val csv = "author,text\r\n\"Doe, Jane\",\"She said \"\"great\"\"\nand left\"\r\nBob,Fine\r\n"

        assertEquals(
            listOf(
                mapOf("author" to "Doe, Jane", "text" to "She said \"great\"\nand left"),
                mapOf("author" to "Bob", "text" to "Fine"),
            ),
            rows(csv),
        )
    }

    @Test
    fun `a byte order mark, a missing final newline and blank lines change nothing`() {
        assertEquals(listOf(mapOf("author" to "A", "text" to "B")), rows("\uFEFFauthor,text\n\nA,B"))
    }

    @Test
    fun `columns may come in any order and optional ones may be left out`() {
        assertEquals(listOf(mapOf("text" to "B", "author" to "A", "rating" to "5")), rows("text,author,rating\nB,A,5\n"))
    }

    @Test
    fun `the source_url header is read as the sourceUrl column`() {
        assertEquals(
            listOf(mapOf("author" to "A", "text" to "B", "sourceUrl" to "https://example.com/r")),
            rows("author,text,source_url\nA,B,https://example.com/r"),
        )
        assertEquals(listOf("column 'sourceUrl' appears twice"), problems("author,text,source_url,sourceUrl\nA,B,C,D").map { it.problem })
    }

    @Test
    fun `an unknown, repeated or missing column fails the whole batch`() {
        assertEquals(listOf("unknown column 'stars'"), problems("author,text,stars\nA,B,5").map { it.problem })
        assertEquals(listOf("column 'text' is missing"), problems("author\nA").map { it.problem })
        assertEquals(listOf("column 'text' appears twice"), problems("author,text,text\nA,B,C").map { it.problem })
    }

    @Test
    fun `an empty upload has no header`() {
        assertEquals(listOf("the header line is missing"), problems("").map { it.problem })
    }

    @Test
    fun `a row with the wrong number of cells names its row`() {
        val found = problems("author,text\nA,B\nC\n")

        assertEquals(listOf(2), found.map { it.row })
    }

    @Test
    fun `an unclosed quote and a stray quote are refused`() {
        problems("author,text\nA,\"never closed")
        problems("author,text\nA,say \"hi\"")
        problems("author,text\nA,\"x\"y")
    }
}
