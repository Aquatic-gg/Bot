package gg.aquatic.bot.analysis.config

import gg.aquatic.bot.analysis.AnalysisInput
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TestTimeSource

class ConfigValidatorTest {
    @TempDir lateinit var root: Path

    @ParameterizedTest
    @CsvSource(
        "count: 1|matches the config schema",
        "count: '0x1F'|matches the config schema",
        "count: '5'|matches the config schema",
        "{count: 1, ratio: '1.5e-2'}|matches the config schema",
        "{count: 1, ratio: '10%'}|$.ratio` expects a number",
        "{count: 1, ratio: 4}|$.ratio` must be at most 2",
        "count: 1.5|$.count` expects an integer",
        "count: 0|$.count` must be at least 1",
        "{}|$.count` is required",
        "{count: 1, typo: hidden}|Unknown key `$.typo",
        "{count: 1, mode: hidden}|$.mode` expects one of",
        "{count: 1, rows: [a, a]}|$.rows[1]` is a duplicate",
        "{count: 1, labels: {red: 0}}|$.labels.red` expects one of",
        "{count: 1, labels: {blue: hidden}}|$.labels.blue` expects a boolean",
        delimiter = '|', quoteCharacter = '"',
    )
    fun `a Waves schema explains the first problem without repeating values`(yaml: String, expected: String) = runTest {
        bundle()
        val reply = validator().validate("waves", "1.0", "stats.yml", input(yaml))
        assertContains(reply, expected)
        assertFalse("hidden" in reply)
    }

    @ParameterizedTest
    @CsvSource(
        "[10, 0xA]|$[1]` is a duplicate",
        "[10, 0o12]|$[1]` is a duplicate",
        "[{count: 10}, {count: 0xA}]|$[1]` is a duplicate",
        "[{count: 10}, {count: 0o12}]|$[1]` is a duplicate",
        "[10, '10', '0xA', '0o12']|matches the config schema",
        "[9007199254740992, 0x20000000000001]|matches the config schema",
        delimiter = '|', quoteCharacter = '"',
    )
    fun `unique items compare numbers by value without coercing quoted text`(yaml: String, expected: String) = runTest {
        bundle(schema = """{"type":"array","uniqueItems":true,"items":{"type":["integer","string","object"]}}""")
        assertContains(validator().validate("waves", "1.0", null, input(yaml)), expected)
    }

    @Test
    fun `exact version changes the accepted type even with a warm cache`() = runTest {
        bundle()
        bundle("2.0", schema = """{"type":"object","properties":{"count":{"type":"boolean"}}}""")
        val validator = validator()
        val input = input("count: true")
        assertContains(validator.validate("waves", "1.0", null, input), "expects an integer")
        assertContains(validator.validate("waves", "2.0", null, input), "matches the config schema")
        assertContains(validator.validate("waves", "2", null, input), "No unique schema")
    }

    @Test
    fun `a replacement bundle is picked up when its cache entry expires`() = runTest {
        val clock = TestTimeSource()
        val schemas = SchemaBundles(root, clock)
        bundle()
        val first = schemas.select("waves", "1.0", "stats.yml")
        bundle(schema = """{"type":"boolean"}""")
        assertEquals(first, schemas.select("waves", "1.0", "stats.yml"))
        clock += 5.minutes
        val replacement = requireNotNull(schemas.select("waves", "1.0", "stats.yml"))
        assertEquals(listOf("boolean"), replacement.types(replacement.root))
    }

    @Test
    fun `ambiguous attachment names require a relative path`() = runTest {
        bundle(path = "shops/*.yml", other = "staff/*.yml")
        val validator = validator()
        val input = input("count: 1")
        assertContains(validator.validate("waves", "1.0", null, input), "No unique schema")
        assertContains(validator.validate("waves", "1.0", "a.yml", input), "No unique schema")
        assertContains(validator.validate("waves", "1.0", "shops/a.yml", input), "matches the config schema")
        assertContains(validator.validate("waves", "1.0", "shops/deep/a.yml", input), "No unique schema")
    }

    @Test
    fun `a relative path cannot escape its declared folder`() = runTest {
        bundle(path = "shops/*.yml")
        val reply = validator().validate("waves", "1.0", "shops/../a.yml", input("count: 1"))
        assertContains(reply, "cannot check")
    }

    @Test
    fun `non-strict fields warn without rejecting additional keys`() = runTest {
        bundle(schema = """{"type":"object","properties":{"name":{"type":"string"}}}""")
        val reply = validator().validate("waves", "1.0", null, input("nme: hidden"))
        assertContains(reply, "Warning: Unknown key `$.nme`")
        assertContains(reply, "`name`")
    }

    @ParameterizedTest
    @CsvSource(
        "type: initial|matches the config schema",
        "{type: nested, child: null}|matches the config schema",
        "{type: nested, child: {type: initial}}|matches the config schema",
        "{type: nested, child: {type: hidden}}|$.child.type` expects one of",
        "{type: nested, child: null, wrong: 0}|Unknown key `$.wrong",
        "type: nested|$.child` is required",
        delimiter = '|',
    )
    fun `recursive choices allow only the active branch fields`(yaml: String, expected: String) = runTest {
        val choices = """
            {"x-waves-discriminator":"type","oneOf":[
                {"type":"object","properties":{"type":{"const":"initial"}},"required":["type"]},
                {"allOf":[{"${'$'}ref":"#/${'$'}defs/Node"},
                   {"properties":{"type":{"const":"nested"}},"required":["type"]}],"unevaluatedProperties":false}
            ]}
        """
        bundle(schema = """
            {"${'$'}defs":{
                "Choice":$choices,
                "Node":{"type":"object","properties":{
                    "child":{"anyOf":[{"${'$'}ref":"#/${'$'}defs/Choice"},{"type":"null"}]}
                },"required":["child"]}
            },"${'$'}ref":"#/${'$'}defs/Choice"}
        """)
        assertContains(validator().validate("waves", "1.0", null, input(yaml)), expected)
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "count: 1\ncount: 2", "count: 1\n---\ncount: 2", "count: !custom 1",
        "count: &n 1\ncopy: *n", "count: [hidden", "count: \uFFFD"])
    fun `unsafe or incomplete YAML returns a generic parsing hint`(yaml: String) = runTest {
        val reply = validator().validate("waves", "1.0", null, input(yaml))
        assertContains(reply, "valid UTF-8 YAML")
        assertFalse("hidden" in reply)
    }

    @Test
    fun `depth is bounded before constructing a tree`() = runTest {
        val nested = input("[".repeat(500) + "0" + "]".repeat(500))
        assertContains(validator().validate("waves", "1.0", null, nested), "24 levels")
    }

    @Test
    fun `length counts UTF-8 bytes even with short lines`() = runTest {
        val yaml = input(("#" + "é".repeat(1024) + "\n").repeat(64) + "count: 1")
        assertContains(validator().validate("waves", "1.0", null, yaml), "128 KiB")
    }

    @Test
    fun `a small YAML file with too many nodes is refused`() = runTest {
        val yaml = input("- 0\n".repeat(8192))
        assertContains(validator().validate("waves", "1.0", null, yaml), "valid UTF-8 YAML")
    }

    @Test
    fun `an oversized schema inside a compressed bundle is refused`() = runTest {
        bundle(schema = """{"type":"object","description":"${"a".repeat(524288)}"}""")
        assertContains(validator().validate("waves", "1.0", null, input("count: 1")), "cannot check")
    }

    @Test
    fun `a clipped line cannot hide a type error behind a valid prefix`() = runTest {
        bundle()
        val yaml = input("count: 1" + " ".repeat(2000) + "units")
        assertContains(validator().validate("waves", "1.0", null, yaml), "cut short")
    }

    @Test
    fun `a clipped prefix is never reported as a complete config`() = runTest {
        val input = AnalysisInput("stats.yml", listOf("count: 1"), true)
        assertContains(validator().validate("waves", "1.0", null, input), "cut short")
    }

    @ParameterizedTest
    @ValueSource(strings = [
        """{"type":"string","format":"email"}""",
        """{"${'$'}ref":"https://example.invalid/config"}""",
        """{"${'$'}ref":"#/${'$'}defs/Loop","${'$'}defs":{"Loop":{"${'$'}ref":"#/${'$'}defs/Loop"}}}""",
        "incomplete",
    ])
    fun `unsupported constraints and invalid references never report validation success`(schema: String) = runTest {
        bundle(schema = schema)
        assertContains(validator().validate("waves", "1.0", null, input("count: 1")), "cannot check")
    }

    @ParameterizedTest
    @CsvSource("Other,1.0,1", "Waves,1.1,1", "Waves,1.0,2")
    fun `a renamed ZIP must still match its manifest`(plugin: String, version: String, format: Int) = runTest {
        bundle(plugin = plugin, declared = version, format = format)
        assertContains(validator().validate("waves", "1.0", null, input("count: 1")), "cannot check")
    }

    private fun TestScope.validator() = ConfigValidator(root, StandardTestDispatcher(testScheduler))

    private fun input(yaml: String) = requireNotNull(AnalysisInput.of("stats.yml", yaml.encodeToByteArray()))

    private fun bundle(
        version: String = "1.0",
        plugin: String = "Waves",
        declared: String = version,
        format: Int = 1,
        path: String = "stats.yml",
        other: String? = null,
        schema: String = STATS,
    ) {
        val directory = Files.createDirectories(root.resolve("waves"))
        ZipOutputStream(Files.newOutputStream(directory.resolve("$version.zip"))).use { zip ->
            val rows = listOfNotNull(path, other).mapIndexed { i, file ->
                zip.entry("file$i.schema.json", """{"${'$'}schema":"https://json-schema.org/draft/2020-12/schema",${schema.trim().drop(1)}""")
                """{"id":"file$i","path":"$file","schema":"file$i.schema.json"}"""
            }
            zip.entry("index.json", """{"format":$format,"plugin":"$plugin","version":"$declared","files":[${rows.joinToString()}]}""")
        }
    }

    private fun ZipOutputStream.entry(name: String, text: String) {
        putNextEntry(ZipEntry(name))
        write(text.encodeToByteArray())
        closeEntry()
    }

    private companion object {
        const val STATS = """
            {"type":"object","required":["count"],"unevaluatedProperties":false,"properties":{
                "count":{"type":["integer","string"],"minimum":1,"pattern":"^([-+]?[0-9]+|0x[0-9a-fA-F]+|0o[0-7]+)$"},
                "ratio":{"type":["number","string"],"maximum":2,
                    "pattern":"^([-+]?(\\.[0-9]+|[0-9]+(\\.[0-9]*)?)([eE][-+]?[0-9]+)?|[-+]?\\.(inf|Inf|INF)|\\.(nan|NaN|NAN))$"},
                "mode":{"type":"string","enum":["local","shared"]},
                "rows":{"type":"array","uniqueItems":true,"items":{"type":"string"}},
                "labels":{"type":"object","propertyNames":{"enum":["blue"]},"additionalProperties":{"type":"boolean"}}
            }}
        """
    }
}
