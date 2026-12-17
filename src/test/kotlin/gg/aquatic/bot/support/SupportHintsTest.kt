package gg.aquatic.bot.support

import gg.aquatic.bot.analysis.AnalysisResult
import gg.aquatic.bot.analysis.Fact
import gg.aquatic.bot.analysis.Finding
import gg.aquatic.bot.analysis.Severity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TestTimeSource

class SupportHintsTest {
    @Test
    fun `concurrent reports share a cooldown and only static fixes leave the analyzer`() = runBlocking {
        val clock = TestTimeSource()
        val hints = SupportHints(clock)
        val finding = Finding("rule", "general", Severity.ERROR, "problem", "Restart.", "secret")
        val results = listOf(AnalysisResult(listOf(Fact("Software", "secret")), listOf(finding, finding)))
        val answers = List(25) { async(Dispatchers.Default) { hints.render(1, results, null) } }.awaitAll()
        assertEquals(listOf("- Restart."), answers.filterNotNull())
        assertEquals("- Restart.", hints.render(2, results, null))
        assertNull(hints.render(1, emptyList(), null))
        assertEquals("- Update.", hints.render(1, results, "Update."))
        clock += 15.minutes
        assertEquals("- Update.\n- Restart.", hints.render(1, results, "Update."))
    }
}
