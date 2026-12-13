package gg.aquatic.bot.analysis

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AnalysisReplyTest {
    private val ZWSP = 0x200B.toChar()

    private fun finding(severity: Severity, explanation: String, fix: String = "Do the fix.", evidence: String? = null, id: String = explanation.take(8)) =
        Finding(id, "general", severity, explanation, fix, evidence)

    private fun reply(vararg results: AnalysisResult, notes: List<String> = emptyList(), explicit: Boolean = true) =
        assertNotNull(AnalysisReply.text(results.toList(), notes, explicit))

    @Test
    fun `text from a log never carries a backtick of its own or a mention`() {
        val hostile = AnalysisResult(
            listOf(Fact("Software", "Paper `x` @everyone <@123456789> @here"), Fact("Root cause", "Oops``` <@&42>")),
            listOf(finding(Severity.ERROR, "It broke.", evidence = "line `with` ticks @everyone\nsecond line <@99>")),
        )

        val text = reply(hostile)

        assertEquals(6, text.count { it == '`' }, text)
        assertContains(text, "Software: `Paper x @${ZWSP}everyone <${ZWSP}@${ZWSP}123456789> @${ZWSP}here`")
        assertContains(text, "Seen in the log: `line with ticks @${ZWSP}everyone second line <${ZWSP}@${ZWSP}99>`")
        assertFalse(text.contains("@everyone"))
        assertFalse(text.contains("<@"))
        assertTrue(text.length <= AnalysisReply.MAX_LENGTH)
    }

    @Test
    fun `a reply is cut to the findings that fit in one message, the most serious first`() {
        val findings = listOf(
            finding(Severity.WARNING, "w".repeat(500), "x".repeat(500), "y".repeat(200), "warn-1"),
            finding(Severity.ERROR, "e".repeat(500), "f".repeat(500), "g".repeat(200), "err-1"),
            finding(Severity.INFO, "i".repeat(500), "j".repeat(500), "k".repeat(200), "info-1"),
        )

        val text = reply(AnalysisResult(listOf(Fact("Software", "Paper 1.21.4")), findings))

        assertTrue(text.length <= AnalysisReply.MAX_LENGTH, "${text.length}")
        assertContains(text, "e".repeat(500))
        assertFalse(text.contains("w".repeat(500)))
        assertContains(text, "Software: `Paper 1.21.4`")
    }

    @Test
    fun `facts so long that they do not all fit leave the first ones within the limit`() {
        val facts = List(40) { Fact("Fact$it", "v".repeat(500)) }

        val text = reply(AnalysisResult(facts, emptyList()))

        assertTrue(text.length <= AnalysisReply.MAX_LENGTH, "${text.length}")
        assertContains(text, "Fact0: ")
        assertFalse(text.contains("Fact39"))
    }

    @Test
    fun `long facts from three sources never push the explanation and the fix out`() {
        val sources = List(3) { source ->
            AnalysisResult(List(4) { Fact("Fact $source-$it", "v".repeat(500)) }, if (source == 0) listOf(finding(Severity.ERROR, "Paper ran out of memory.", "Give it more memory.", "OutOfMemoryError")) else emptyList())
        }

        val text = reply(*sources.toTypedArray(), notes = listOf("only the first 2 MB were read"))

        assertTrue(text.length <= AnalysisReply.MAX_LENGTH, "${text.length}")
        assertContains(text, "I read the log and found:")
        assertContains(text, "Paper ran out of memory.")
        assertContains(text, "Fix: Give it more memory.")
        assertContains(text, "Note: only the first 2 MB were read")
    }

    @Test
    fun `a file name in a note cannot format the message`() {
        val text = reply(AnalysisResult(emptyList(), emptyList()), notes = listOf("could not read **[click](https://evil.tld)** `x`_y_~z~.log"))

        assertContains(text, "Note: could not read \\*\\*\\[click\\]\\(https://evil.tld\\)\\*\\* x\\_y\\_\\~z\\~.log")
        assertEquals(0, text.count { it == '`' })
    }

    @Test
    fun `findings are listed from the most serious down and at most five`() {
        val findings = Severity.entries.flatMap { severity -> List(3) { finding(severity, "${severity.name} number $it", id = "${severity.name}-$it") } }

        val text = reply(AnalysisResult(emptyList(), findings))

        val order = Regex("""\*\*(\w+):\*\*""").findAll(text).map { it.groupValues[1] }.toList()
        assertEquals(listOf("Error", "Error", "Error", "Warning", "Warning"), order)
    }

    @Test
    fun `notes are said in the reply`() {
        val text = reply(
            AnalysisResult(listOf(Fact("Minecraft", "1.21.4")), emptyList()),
            notes = listOf("only the first 2 MB were read", "analysis stopped after 2 s", "could not read latest.log"),
        )

        assertContains(text, "Note: only the first 2 MB were read")
        assertContains(text, "Note: analysis stopped after 2 s")
        assertContains(text, "Note: could not read latest.log")
    }

    @Test
    fun `a pasted text that showed nothing stays silent but a file or link that showed nothing is answered`() {
        assertNull(AnalysisReply.text(listOf(AnalysisResult(emptyList(), emptyList())), listOf("analysis stopped after 2 s"), explicit = false))

        val text = reply(AnalysisResult(emptyList(), emptyList()), notes = listOf("could not read latest.log"))

        assertContains(text, "found no problem I know how to fix")
        assertContains(text, "Note: could not read latest.log")
    }
}
