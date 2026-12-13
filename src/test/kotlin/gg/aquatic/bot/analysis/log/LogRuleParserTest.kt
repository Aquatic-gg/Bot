package gg.aquatic.bot.analysis.log

import gg.aquatic.bot.analysis.Severity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class LogRuleParserTest {
    private fun rule(
        id: String = "good-rule",
        pattern: String = "'Boom'",
        severity: String = "error",
        fix: String? = "Restart it.",
    ) = buildString {
        appendLine("  - id: $id")
        appendLine("    pattern: $pattern")
        appendLine("    product: general")
        appendLine("    severity: $severity")
        appendLine("    explanation: It broke.")
        if (fix != null) appendLine("    fix: $fix")
    }

    private fun file(vararg rules: String) = ("rules:\n" + rules.joinToString("")).toByteArray()

    private fun parse(vararg rules: String) = LogRuleParser.parse("x.yml", file(*rules))

    private fun assertBad(id: String, reasonPart: String, vararg rules: String) {
        val results = parse(*rules, rule(id = "sibling"))
        val invalid = assertIs<LogRuleParse.Invalid>(results.first())
        assertEquals(id, invalid.ruleId)
        assertEquals("x.yml", invalid.file)
        assertTrue(reasonPart in invalid.reason, invalid.reason)
        val sibling = assertIs<LogRuleParse.Valid>(results.last())
        assertEquals("sibling", sibling.rule.id)
    }

    @Test
    fun `a good rule is read with its pattern and severity`() {
        val valid = assertIs<LogRuleParse.Valid>(parse(rule(severity = "warning")).single())
        assertEquals(Severity.WARNING, valid.rule.severity)
        assertEquals("Restart it.", valid.rule.fix)
        assertTrue(valid.rule.pattern.containsMatchIn("a Boom here"))
    }

    @Test
    fun `a bad regex is invalid and the sibling is kept`() = assertBad("bad-regex", "regular expression", rule(id = "bad-regex", pattern = "'(unclosed'"))

    @Test
    fun `a missing fix is invalid and the sibling is kept`() = assertBad("no-fix", "missing \"fix\"", rule(id = "no-fix", fix = null))

    @Test
    fun `an unknown severity is invalid and the sibling is kept`() = assertBad("bad-level", "severity", rule(id = "bad-level", severity = "fatal"))

    @Test
    fun `a pattern over 300 characters is invalid and the sibling is kept`() =
        assertBad("long-one", "300", rule(id = "long-one", pattern = "'" + "a".repeat(301) + "'"))

    @Test
    fun `a repeated id in one file is invalid and the first is kept`() {
        val results = parse(rule(id = "same-id"), rule(id = "same-id"))
        assertIs<LogRuleParse.Valid>(results[0])
        assertEquals("same-id", assertIs<LogRuleParse.Invalid>(results[1]).ruleId)
    }

    @Test
    fun `a pattern that repeats a repeating group is invalid`() {
        for (pattern in listOf("(a+)+$", "(a*)*", "((ab)+c)+", "(\\w+\\s?){2,}\\.\\d+", "(x+y)*")) {
            assertBad("nested", "backtrack", rule(id = "nested", pattern = "'${pattern.replace("'", "''")}'"))
        }
    }

    @Test
    fun `plain repeats, bounded group repeats and escaped parentheses are allowed`() {
        for (pattern in listOf("a+b*", "(ab)+", "(a|b)?c+", "\\(a+\\)+", "[(a+]+", "(a{1,3})+")) {
            assertIs<LogRuleParse.Valid>(parse(rule(pattern = "'${pattern.replace("'", "''")}'")).single(), pattern)
        }
    }

    @Test
    fun `a mention in the fix is invalid`() = assertBad("pings", "mention", rule(id = "pings", fix = "ping @everyone"))

    @Test
    fun `an unparsable file is one invalid result`() {
        val results = LogRuleParser.parse("broken.yml", "rules: [unclosed\n  - x: : :".toByteArray())
        val invalid = assertIs<LogRuleParse.Invalid>(results.single())
        assertEquals("broken.yml", invalid.file)
        assertEquals(null, invalid.ruleId)
    }

    @Test
    fun `a duplicate key in a rule makes the file invalid`() {
        val results = LogRuleParser.parse("x.yml", "rules:\n  - id: a-rule\n    id: b-rule\n".toByteArray())
        assertIs<LogRuleParse.Invalid>(results.single())
    }

    @Test
    fun `an alias bomb is rejected`() {
        val bomb = buildString {
            appendLine("a0: &a0 [x, x, x, x, x, x, x, x, x, x]")
            for (level in 1..9) appendLine("a$level: &a$level [${List(10) { "*a${level - 1}" }.joinToString(", ")}]")
            appendLine("rules: [*a9]")
        }
        val results = LogRuleParser.parse("bomb.yml", bomb.toByteArray())
        assertIs<LogRuleParse.Invalid>(results.single())
    }

    @Test
    fun `a file over the size limit is rejected`() {
        val big = "rules: []\n# " + "x".repeat(LogRuleParser.MAX_FILE_CHARS)
        assertIs<LogRuleParse.Invalid>(LogRuleParser.parse("big.yml", big.toByteArray()).single())
    }
}
