package gg.aquatic.bot.analysis.log

import gg.aquatic.bot.analysis.Severity
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.regex.PatternSyntaxException
import org.snakeyaml.engine.v2.api.Load
import org.snakeyaml.engine.v2.api.LoadSettings

/** Reads one log rule file: a root `rules:` list of maps with `id`, `pattern`, `product`, `severity`, `explanation` and `fix`. */
internal object LogRuleParser {
    const val MAX_PATTERN = 300
    const val MAX_TEXT = 500
    const val MAX_FILE_CHARS = 256 * 1024
    const val MAX_ALIASES = 10

    private val ID = Regex("[a-z0-9-]{1,48}")
    private val PRODUCT = Regex("[a-z0-9-]{1,32}")
    private val MENTION = Regex("@everyone|@here|<@", RegexOption.IGNORE_CASE)
    private val KEYS = setOf("id", "pattern", "product", "severity", "explanation", "fix")

    fun parse(fileName: String, bytes: ByteArray): List<LogRuleParse> {
        fun whole(reason: String) = listOf(LogRuleParse.Invalid(fileName, null, reason))

        if (!fileName.endsWith(".yml")) return whole("the file name must end with .yml")
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: CharacterCodingException) {
            return whole("the file is not valid UTF-8")
        }

        if (text.length > MAX_FILE_CHARS) return whole("the file is longer than $MAX_FILE_CHARS characters")

        val root = try {
            Load(settings()).loadFromString(text)
        } catch (e: RuntimeException) {
            return whole("the file is not valid YAML or breaks a limit: ${e.message.orEmpty().lineSequence().firstOrNull().orEmpty().take(120)}")
        }
        val rules = (root as? Map<*, *>)?.takeIf { it.keys == setOf("rules") }?.get("rules") as? List<*>
            ?: return whole("the file must hold a single \"rules\" list")

        val seen = HashSet<String>()
        return rules.map { parseRule(fileName, it, seen) }
    }

    private fun settings(): LoadSettings = LoadSettings.builder()
        .setAllowDuplicateKeys(false)
        .setMaxAliasesForCollections(MAX_ALIASES)
        .setCodePointLimit(MAX_FILE_CHARS)
        .build()

    private fun parseRule(file: String, node: Any?, seen: MutableSet<String>): LogRuleParse {
        val map = node as? Map<*, *> ?: return LogRuleParse.Invalid(file, null, "a rule must be a map of keys")
        val id = (map["id"] as? String)?.takeIf { ID.matches(it) }
            ?: return LogRuleParse.Invalid(file, null, "the id must be 1 to 48 characters: lower-case letters, digits and dashes")

        fun invalid(reason: String) = LogRuleParse.Invalid(file, id, reason)
        fun text(key: String): String? = map[key] as? String

        val unknown = map.keys.firstOrNull { it !in KEYS }
        if (unknown != null) return invalid("unknown key \"${unknown.toString().take(40)}\"")
        if (!seen.add(id)) return invalid("the id is used twice in this file")

        val pattern = text("pattern") ?: return invalid("missing \"pattern\"")
        if (pattern.isEmpty() || pattern.length > MAX_PATTERN) return invalid("the pattern must be 1 to $MAX_PATTERN characters")
        val regex = try {
            Regex(pattern)
        } catch (e: PatternSyntaxException) {
            return invalid("the pattern is not a valid regular expression: ${e.description}")
        }
        if (NestedQuantifier.isNested(pattern)) return invalid("the pattern repeats a group that already repeats without bound, which can backtrack for ever")

        val product = text("product") ?: return invalid("missing \"product\"")
        if (!PRODUCT.matches(product)) return invalid("the product must be 1 to 32 characters: lower-case letters, digits and dashes")

        val severityName = text("severity") ?: return invalid("missing \"severity\"")
        val severity = Severity.entries.firstOrNull { it.name.equals(severityName, ignoreCase = true) }
            ?: return invalid("the severity must be one of ${Severity.entries.joinToString { it.name.lowercase() }}")

        val explanation = text("explanation") ?: return invalid("missing \"explanation\"")
        val fix = text("fix") ?: return invalid("missing \"fix\"")
        for ((name, value) in listOf("explanation" to explanation, "fix" to fix)) {
            if (value.isBlank() || value.length > MAX_TEXT) return invalid("the $name must be 1 to $MAX_TEXT characters")
            if (MENTION.containsMatchIn(value)) return invalid("the $name must not contain @everyone, @here or a <@ mention")
        }
        return LogRuleParse.Valid(LogRule(id, regex, product, severity, explanation.trim(), fix.trim()))
    }
}
