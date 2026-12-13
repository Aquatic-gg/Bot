package gg.aquatic.bot.analysis.log

import kotlin.test.Test
import kotlin.test.assertEquals

class LogRuleCatalogTest {
    private fun file(vararg ids: String) =
        ("rules:\n" + ids.joinToString("") { "  - {id: $it, pattern: 'x', product: general, severity: info, explanation: e, fix: f}\n" }).toByteArray()

    private fun reader(files: Map<String, ByteArray>, index: String? = files.keys.joinToString("\n")): (String) -> ByteArray? = { name ->
        if (name == "index.txt") index?.toByteArray() else files[name]
    }

    @Test
    fun `an unparsable file is reported while the other file loads`() {
        val load = LogRuleCatalog.load(reader(mapOf("a.yml" to "rules: [unclosed".toByteArray(), "b.yml" to file("b-one", "b-two"))))
        assertEquals(listOf("b-one", "b-two"), load.catalog.rules.map { it.id })
        assertEquals(listOf("a.yml"), load.problems.map { it.file })
    }

    @Test
    fun `a duplicate id across files is rejected and the first is kept`() {
        val load = LogRuleCatalog.load(reader(mapOf("a.yml" to file("same-id"), "b.yml" to file("same-id", "other-id"))))
        assertEquals(listOf("same-id", "other-id"), load.catalog.rules.map { it.id })
        assertEquals(listOf("b.yml" to "same-id"), load.problems.map { it.file to it.ruleId })
    }

    @Test
    fun `a missing index, a missing file and a path in the index are problems`() {
        assertEquals(listOf("index.txt"), LogRuleCatalog.load(reader(emptyMap(), index = null)).problems.map { it.file })
        val load = LogRuleCatalog.load(reader(mapOf("a.yml" to file("a-one")), index = "a.yml\ngone.yml\n../x.yml\nA.yml\n"))
        assertEquals(listOf("a-one"), load.catalog.rules.map { it.id })
        assertEquals(listOf("gone.yml", "../x.yml", "A.yml"), load.problems.map { it.file })
    }
}
