package gg.aquatic.bot.audit

import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AuditFormatterTest {
    private val at = OffsetDateTime.ofInstant(Instant.ofEpochSecond(1_700_000_000), ZoneOffset.UTC)

    private fun entry(
        id: Long = 1,
        actor: Actor? = Actor.Staff(111L),
        reason: String = "because",
        before: Snapshot? = null,
        after: Snapshot? = null,
    ) = AuditEntry(id, at, actor, AuditAction("product.update"), AuditTarget(AuditTargetKind.PRODUCT, 7L), null, reason, before, after)

    @Test
    fun `an entry shows time, actor, action, reason and the changed keys sorted`() {
        val text = AuditFormatter.format(
            AuditPage(
                listOf(
                    entry(
                        reason = "renamed",
                        before = Snapshot(mapOf("name" to "Old", "role" to null, "same" to "x")),
                        after = Snapshot(mapOf("name" to "New", "role" to "5", "same" to "x")),
                    ),
                ),
                older = 0,
            ),
        )

        assertEquals("<t:1700000000:f> <@111> product.update: renamed (name, role)", text)
    }

    @Test
    fun `a system source is shown as is and an erased staff member as erased`() {
        val text = AuditFormatter.format(
            AuditPage(listOf(entry(actor = Actor.System("license:expiry")), entry(id = 2, actor = null)), older = 0),
        )

        assertEquals(
            "<t:1700000000:f> license:expiry product.update: because\n<t:1700000000:f> erased product.update: because",
            text,
        )
    }

    @Test
    fun `reason markdown is escaped and line breaks become spaces`() {
        val text = AuditFormatter.format(AuditPage(listOf(entry(reason = "**b**\nc")), older = 0))

        assertEquals("<t:1700000000:f> <@111> product.update: \\*\\*b\\*\\* c", text)
    }

    @Test
    fun `a long line cut in the middle of an emoji loses the emoji whole`() {
        val text = AuditFormatter.format(AuditPage(listOf(entry(reason = "x".repeat(258) + "😀" + "tail")), older = 0))

        assertTrue(text.endsWith("x…"), text.takeLast(5))
        assertTrue(text.none { Character.isSurrogate(it) })
    }

    @Test
    fun `the older count is never negative when a purge ran between the two reads`() {
        assertEquals(0L, AuditPage.of(listOf(entry(), entry(id = 2)), total = 1).older)
        assertEquals(3L, AuditPage.of(listOf(entry()), total = 4).older)
    }

    @Test
    fun `an empty page says so`() {
        assertEquals("No audit entries.", AuditFormatter.format(AuditPage(emptyList(), older = 0)))
    }

    @Test
    fun `a long history keeps the newest lines within 2000 characters and counts every entry left out`() {
        val entries = (0 until 25).map { entry(id = it + 1L, reason = "r$it " + "x".repeat(400)) }

        val text = AuditFormatter.format(AuditPage(entries, older = 3))

        val lines = text.lines()
        assertEquals("22 older entries not shown", lines.first())
        assertEquals(6, lines.size - 1)
        assertTrue(lines.last().contains("r24 "), lines.last())
        assertTrue(lines[1].contains("r19 "), lines[1])
        assertTrue(text.length <= AuditFormatter.MAX_LENGTH, "${text.length}")
    }

    @Test
    fun `entries hidden by the query alone are counted, singular for one`() {
        val text = AuditFormatter.format(AuditPage(listOf(entry()), older = 1))

        assertEquals("1 older entry not shown\n<t:1700000000:f> <@111> product.update: because", text)
    }
}
