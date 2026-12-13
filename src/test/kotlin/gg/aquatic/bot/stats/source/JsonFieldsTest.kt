package gg.aquatic.bot.stats.source

import kotlinx.serialization.json.JsonElement
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class JsonFieldsTest {
    private fun json(text: String): JsonElement = checkNotNull(JsonFields.parse(text.toByteArray()))

    @Test
    fun `malformed bodies parse to nothing`() {
        for (body in listOf("", "{", "[1,", "not json", "{\"a\":}")) assertNull(JsonFields.parse(body.toByteArray()), body)
        assertNull(JsonFields.parse(byteArrayOf(0x7B, 0xC3.toByte(), 0x28, 0x7D)))
    }

    @Test
    fun `a member is found along nested objects and anything else is null`() {
        val body = json("""{"a":{"b":7},"c":[1]}""")

        assertEquals("7", JsonFields.member(body, "a", "b").toString())
        assertNull(JsonFields.member(body, "a", "x"))
        assertNull(JsonFields.member(body, "c", "x"))
        assertNull(JsonFields.member(body, "b", "b"))
        assertNull(JsonFields.member(null, "a"))
    }

    @Test
    fun `a rating is a number from 0 to 5 rounded to two decimals`() {
        val cases = mapOf(
            "4.63" to 4.63, "4.6349" to 4.63, "5" to 5.0, "0" to 0.0, "3" to 3.0,
            "5.01" to null, "-0.1" to null, "1e999" to null, "\"4.5\"" to null, "null" to null, "true" to null, "[4.5]" to null,
        )
        for ((text, expected) in cases) assertEquals(expected, JsonFields.rating(json(text)), text)
        assertNull(JsonFields.rating(null))
    }

    @Test
    fun `a count is a whole number from 0 to a billion`() {
        val cases = mapOf(
            "0" to 0, "128" to 128, "1000000000" to 1_000_000_000, "12.0" to 12,
            "1000000001" to null, "-1" to null, "2.5" to null, "\"12\"" to null, "null" to null, "1e30" to null, "{}" to null,
        )
        for ((text, expected) in cases) assertEquals(expected, JsonFields.count(json(text)), text)
    }

    @Test
    fun `a version is a short token of version characters`() {
        val cases = mapOf(
            "\"4.2.1\"" to "4.2.1", "\" 1.0.0-beta+7 \"" to "1.0.0-beta+7", "\"v2_1\"" to "v2_1",
            "\"1.0 [fix]\"" to null, "\"\"" to null, "\"" + "1".repeat(65) + "\"" to null, "42" to null, "null" to null,
            "\"<b>1</b>\"" to null,
        )
        for ((text, expected) in cases) assertEquals(expected, JsonFields.version(json(text)), text)
    }

    @Test
    fun `game versions keep the well-formed ones in order without repeats and at most thirty`() {
        assertEquals(
            listOf("1.20", "1.21.x", "26.1"),
            JsonFields.mcVersions(json("""["1.20","bad","1.21.x","1.20",5,null,"26.1","1.2.3.4.5.6.7.8.9.0.1"]""")),
        )
        assertEquals(emptyList(), JsonFields.mcVersions(json("""{"a":1}""")))
        assertEquals(emptyList(), JsonFields.mcVersions(null))
        val many = (1..60).joinToString(",", "[", "]") { "\"1.$it\"" }
        assertEquals((1..30).map { "1.$it" }, JsonFields.mcVersions(json(many)))
    }
}
