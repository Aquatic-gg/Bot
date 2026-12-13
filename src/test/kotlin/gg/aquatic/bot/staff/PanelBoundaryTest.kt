package gg.aquatic.bot.staff

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.readLines
import kotlin.io.path.relativeTo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PanelBoundaryTest {
    private val root = Path.of("src/main/kotlin")

    private fun sources(): List<Path> = Files.walk(root).use { stream ->
        stream.filter { it.isRegularFile() && it.name.endsWith(".kt") }.toList()
    }

    private fun panelImports(file: Path): List<String> =
        file.readLines().map { it.trim() }.filter { line ->
            // A string literal such as a logger name is not a reference.
            "$PANEL_PACKAGE." in line.replace(STRING_LITERAL, "") && !line.startsWith("package ")
        }

    @Test
    fun `only the composition root imports from the panel package, and only Panel`() {
        val files = sources()
        assertTrue(files.isNotEmpty(), "no sources found under $root")

        val offenders = files
            .map { it.relativeTo(root).invariantSeparatorsPathString }
            .filterNot { it.startsWith("gg/aquatic/bot/panel/") }
            .associateWith { panelImports(root.resolve(it)) }
            .filterValues { it.isNotEmpty() }

        assertEquals(mapOf(ROOT to listOf("import $PANEL_PACKAGE.Panel")), offenders)
    }

    private companion object {
        const val PANEL_PACKAGE = "gg.aquatic.bot.panel"
        val STRING_LITERAL = Regex("\"[^\"]*\"")
        const val ROOT = "gg/aquatic/bot/app/BotApplication.kt"
    }
}
