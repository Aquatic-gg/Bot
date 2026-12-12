package gg.aquatic.bot.audit

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ReasonTest {
    private val accepted = listOf(
        "abc" to "abc",
        "  padded reason \t" to "padded reason",
        "x".repeat(500) to "x".repeat(500),
        "line one\nline two" to "line one\nline two",
        "\n\nrefund after chargeback\n" to "refund after chargeback",
        "😀".repeat(500) to "😀".repeat(500),
    )

    private val refused = listOf(
        "",
        "ab",
        "   ab   ",
        "x".repeat(501),
        "😀".repeat(501),
        "tab\tinside",
        "carriage\rreturn",
        "bell\u0007here",
        "nul\u0000byte",
        "escape\u001bcode",
        "delete\u007fchar",
    )

    @Test
    fun `accepted reasons are trimmed and kept`() {
        for ((raw, expected) in accepted) {
            assertEquals(expected, Reason.parse(raw)?.text, "input of length ${raw.length}")
        }
    }

    @Test
    fun `refused reasons parse to null`() {
        for (raw in refused) {
            assertNull(Reason.parse(raw), "input '${raw.replace("\n", "\\n")}'")
        }
    }
}
