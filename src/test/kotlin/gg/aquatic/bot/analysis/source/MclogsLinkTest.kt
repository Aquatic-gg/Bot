package gg.aquatic.bot.analysis.source

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MclogsLinkTest {
    @Test
    fun `a https mclo gs link with and without www gives its id`() {
        assertEquals(TextSource.Mclogs("Ab12"), MclogsLink.parse("https://mclo.gs/Ab12"))
        assertEquals(TextSource.Mclogs("Ab12"), MclogsLink.parse("https://www.mclo.gs/Ab12"))
        assertEquals(TextSource.Mclogs("x".repeat(32)), MclogsLink.parse("https://mclo.gs/" + "x".repeat(32)))
    }

    @Test
    fun `anything that is not exactly a mclo gs log link gives nothing`() {
        val hostile = listOf(
            "http://mclo.gs/Ab12",
            "https://mclo.gs.evil.tld/Ab12",
            "https://evil.tld/mclo.gs/Ab12",
            "https://mclo.gs@evil.tld/x",
            "https://mclo.gs:8443/Ab12",
            "https://mclo.gs/" + "x".repeat(33),
            "https://mclo.gs/../Ab12",
            "https://mclo.gs/Ab12/",
            "https://mclo.gs/Ab12?next=https://evil.tld",
            "https://mclo.gs/",
            "https://api.mclo.gs/1/raw/Ab12",
            "not a link",
        )
        for (text in hostile) assertNull(MclogsLink.parse(text), text)
    }
}
