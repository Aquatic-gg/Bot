package gg.aquatic.bot.analysis.log

import gg.aquatic.bot.analysis.AnalysisInput
import gg.aquatic.bot.analysis.AnalysisResult
import gg.aquatic.bot.analysis.Deadline
import gg.aquatic.bot.analysis.Fact
import gg.aquatic.bot.analysis.Severity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class LogAnalyzerFixtureTest {
    private val analyzer = LogAnalyzer(LogRuleCatalog.loadFromClasspath().catalog)

    private fun analyze(fixture: String): AnalysisResult {
        val bytes = LogAnalyzerFixtureTest::class.java.getResourceAsStream("/logs/$fixture")?.use { it.readBytes() }
        val input = assertNotNull(AnalysisInput.of(fixture, assertNotNull(bytes, fixture)), fixture)
        return analyzer.analyze(input, Deadline.ofMillis())
    }

    @Test
    fun `a Paper log with a plugin built for a newer Java is explained with the Java fix`() {
        val result = analyze("paper-java-too-old.log")
        val finding = result.findings.single()
        assertEquals("java-too-old", finding.ruleId)
        assertEquals(Severity.ERROR, finding.severity)
        assertEquals("A plugin was built for a newer Java than the one your server is running, so the server cannot load it.", finding.explanation)
        assertEquals(
            "Start the server with the Java version the plugin asks for (Minecraft 1.20.5 and newer needs Java 21 or newer), or install a plugin version built for your Java.",
            finding.fix,
        )
        val evidence = assertNotNull(finding.evidence)
        assertTrue(evidence.startsWith("org.bukkit.plugin.InvalidPluginException: java.lang.UnsupportedClassVersionError: com/example/legacy/LegacyPlugin"))
        assertEquals(200, evidence.length)
        assertFalse(result.partial)
        assertEquals(
            listOf(
                Fact("Software", "Paper 1.21.4-100-main@1a2b3c4"),
                Fact("Minecraft", "1.21.4"),
                Fact("Plugins", "ExampleCore 2.3.0, ExampleShop 1.0.1"),
            ),
            result.facts.take(3),
        )
        assertTrue(result.facts.contains(Fact("Failing code", "com.example.legacy.LoaderShim.define(LoaderShim.java:42)")))
        assertTrue(result.facts.single { it.label == "Root cause" }.value.startsWith("java.lang.UnsupportedClassVersionError: com/example/legacy/LegacyPlugin"))
    }

    @Test
    fun `a Spigot log with a missing plugin names the dependency fix`() {
        val result = analyze("spigot-missing-dependency.log")
        val finding = result.findings.single()
        assertEquals("missing-dependency", finding.ruleId)
        assertEquals("A plugin needs another plugin that is not installed, so it was not loaded.", finding.explanation)
        assertEquals(
            "Install the plugin named in the error (it is listed after the error text) into the plugins folder, then restart the server.",
            finding.fix,
        )
        assertEquals("org.bukkit.plugin.UnknownDependencyException: ExampleEconomyApi", finding.evidence)
        assertEquals(Fact("Software", "CraftBukkit 4120-Spigot-abcdef1-1234567"), result.facts[0])
        assertEquals(Fact("Minecraft", "1.20.4"), result.facts[1])
        assertEquals(Fact("Root cause", "org.bukkit.plugin.UnknownDependencyException: ExampleEconomyApi"), result.facts.single { it.label == "Root cause" })
        assertEquals(
            Fact("Failing code", "org.bukkit.plugin.SimplePluginManager.loadPlugins(SimplePluginManager.java:228)"),
            result.facts.single { it.label == "Failing code" },
        )
    }

    @Test
    fun `a Folia log that cannot bind its port explains the port fix`() {
        val result = analyze("folia-port-bind.log")
        val finding = result.findings.single()
        assertEquals("port-bind", finding.ruleId)
        assertEquals("The server could not open its port because another program, often a second copy of the server, is already using it.", finding.explanation)
        assertEquals(
            "Stop the other server using that port, or change server-port in server.properties to a free port, then start again.",
            finding.fix,
        )
        assertEquals("[09:00:02 ERROR]: **** FAILED TO BIND TO PORT!", finding.evidence)
        assertEquals(Fact("Software", "Folia 1.21.4-6-ver/1.21.4@9f8e7d6"), result.facts[0])
        assertEquals(Fact("Minecraft", "1.21.4"), result.facts[1])
        assertTrue(result.facts.none { it.label == "Root cause" })
    }

    @Test
    fun `a clean Purpur log has no finding but still reports the environment`() {
        val result = analyze("purpur-clean.log")
        assertEquals(emptyList(), result.findings)
        assertFalse(result.partial)
        assertEquals(
            listOf(
                Fact("Software", "Purpur 1.21.4-2300-HEAD@5e6f7a8"),
                Fact("Minecraft", "1.21.4"),
                Fact("Plugins", "ExampleCore 2.3.0, ExampleWarps 1.2.0"),
            ),
            result.facts,
        )
    }
}
