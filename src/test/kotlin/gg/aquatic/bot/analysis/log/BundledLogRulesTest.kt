package gg.aquatic.bot.analysis.log

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class BundledLogRulesTest {
    private val load = LogRuleCatalog.loadFromClasspath()

    @Test
    fun `the bundled rules load from the classpath index without problems`() {
        assertEquals(emptyList(), load.problems)
        for (id in listOf("java-too-old", "missing-dependency", "port-bind", "out-of-memory", "ambiguous-plugin-name")) {
            assertNotNull(load.catalog.find(id), id)
        }
    }

    @Test
    fun `the bundled patterns match real server log lines`() {
        val lines = mapOf(
            "java-too-old" to "java.lang.UnsupportedClassVersionError: com/example/Plugin has been compiled by a more recent version of the Java Runtime (class file version 65.0)",
            "missing-dependency" to "org.bukkit.plugin.UnknownDependencyException: Vault",
            "port-bind" to "[18:02:11 ERROR]: **** FAILED TO BIND TO PORT!",
            "out-of-memory" to "java.lang.OutOfMemoryError: Java heap space",
            "ambiguous-plugin-name" to "[18:02:11 ERROR]: Ambiguous plugin name `Example' for files `plugins/a.jar' and `plugins/b.jar' in `plugins'",
        )
        for ((id, line) in lines) {
            assertTrue(assertNotNull(load.catalog.find(id), id).pattern.containsMatchIn(line), id)
        }
    }
}
