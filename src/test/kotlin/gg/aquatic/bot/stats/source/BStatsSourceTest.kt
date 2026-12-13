package gg.aquatic.bot.stats.source

import gg.aquatic.bot.stats.fetch.FetchResult
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

class BStatsSourceTest {
    private val servers = "https://bstats.org/api/v1/plugins/4321/charts/servers/data?maxElements=1"
    private val players = "https://bstats.org/api/v1/plugins/4321/charts/players/data?maxElements=1"

    private fun fetch(fetcher: FakeFetcher) = runBlocking { BStatsSource(fetcher).fetch(4321) }

    @Test
    fun `the fixture answers give the newest server and player counts`() {
        val fetcher = FakeFetcher().answerFixture(servers, "bstats-servers.json").answerFixture(players, "bstats-players.json")

        assertEquals(SourceResult.Ok(ServerSnapshot(1234, 5678)), fetch(fetcher))
        assertEquals(setOf("bstats.org"), fetcher.requests.flatMap { it.allowedHosts }.toSet())
        assertEquals(true, fetcher.requests.all { it.maxBytes == 64 * 1024 })
    }

    @Test
    fun `when more than one point comes back the last pair counts`() {
        val fetcher = FakeFetcher()
            .answerJson(servers, "[[1,10],[2,20],[3,30]]")
            .answerJson(players, "[[1,100],[3,300]]")

        assertEquals(SourceResult.Ok(ServerSnapshot(30, 300)), fetch(fetcher))
    }

    @Test
    fun `a plugin without data is unavailable, not a failure`() {
        val fetcher = FakeFetcher().answerJson(servers, "[]").answerJson(players, "[]")

        assertEquals(SourceResult.Unavailable("no servers data"), fetch(fetcher))
    }

    @Test
    fun `a pair of the wrong shape or a value out of range is malformed`() {
        val bodies = listOf(
            "[[1]]", "[[1,2,3]]", "[1,2]", """[[1,"12"]]""", "[[1,-4]]", "[[1,2000000000]]", "[[1,1.5]]", "[[1,null]]",
            "{}", "[[1,5]", "", "<html></html>",
        )
        for (body in bodies) {
            val fetcher = FakeFetcher().answerJson(servers, body).answerJson(players, "[[1,5]]")
            assertEquals(FetchFailures.MALFORMED, fetch(fetcher), body)
        }
    }

    @Test
    fun `one chart failing fails the whole snapshot so no half value is stored`() {
        val fetcher = FakeFetcher().answerJson(servers, "[[1,10]]").answer(players, FetchResult.Status(429, 5.seconds))

        assertEquals(SourceResult.Failed("http 429", 5.seconds), fetch(fetcher))
    }

    @Test
    fun `the first failure stops the second request`() {
        val fetcher = FakeFetcher().answer(servers, FetchResult.Timeout)

        assertEquals(SourceResult.Failed("timeout"), fetch(fetcher))
        assertEquals(listOf(servers), fetcher.requests.map { it.url })
    }
}
