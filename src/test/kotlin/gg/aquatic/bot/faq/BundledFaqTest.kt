package gg.aquatic.bot.faq

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class BundledFaqTest {
    @Test
    fun `the bundled entries load from the classpath index without problems`() {
        val load = FaqCatalog.loadFromClasspath()
        assertEquals(emptyList(), load.problems)
        assertTrue(load.catalog.entries.isNotEmpty())
        assertNotNull(load.catalog.find("staff-commands-access"))
        assertNotNull(load.catalog.find("license-role-timing"))
    }
}
