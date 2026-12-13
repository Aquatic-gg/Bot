package gg.aquatic.bot.stats.source

import gg.aquatic.bot.stats.fetch.FetchResult
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ModrinthSourceTest {
    private val project = "https://api.modrinth.com/v2/project/crates"
    private val versions = "https://api.modrinth.com/v2/versions?ids=%5B%22aaa%22%2C%22bbb%22%2C%22ccc%22%2C%22ddd%22%5D"
    private val ids = """{"versions":["aaa","bbb","ccc","ddd"]}"""
    private val ref = SourceRef.Modrinth("crates")

    private fun fetch(fetcher: FakeFetcher) = runBlocking { ModrinthSource(fetcher).fetch(ref) }

    @Test
    fun `the newest release gives the version, the project its game versions, and there is no rating`() {
        val fetcher = FakeFetcher().answerFixture(project, "modrinth-project.json").answerFixture(versions, "modrinth-versions.json")

        assertEquals(
            SourceResult.Ok(MarketSnapshot("1.5.0", listOf("1.20.4", "1.21", "1.21.1", "1.21.x"), null, null)),
            fetch(fetcher),
        )
        assertEquals(setOf("api.modrinth.com"), fetcher.requests.flatMap { it.allowedHosts }.toSet())
    }

    @Test
    fun `a project with only prereleases reports the newest of them`() {
        val fetcher = FakeFetcher().answerJson(project, ids).answerJson(
            versions,
            """[{"version_number":"0.1.0-alpha","version_type":"alpha","date_published":"2025-01-01T00:00:00Z"},
               {"version_number":"0.2.0-beta","version_type":"beta","date_published":"2025-02-01T00:00:00Z"}]""",
        )

        assertEquals(SourceResult.Ok(MarketSnapshot("0.2.0-beta", emptyList(), null, null)), fetch(fetcher))
    }

    @Test
    fun `a project without versions has no version while its game versions are kept`() {
        val fetcher = FakeFetcher().answerJson(project, """{"game_versions":["1.21"],"versions":["aaa"]}""")
            .answerJson("https://api.modrinth.com/v2/versions?ids=%5B%22aaa%22%5D", "[]")

        assertEquals(SourceResult.Ok(MarketSnapshot(null, listOf("1.21"), null, null)), fetch(fetcher))
    }

    @Test
    fun `a project with no version ids asks for no list`() {
        val fetcher = FakeFetcher().answerJson(project, """{"game_versions":["1.21"]}""")

        assertEquals(SourceResult.Ok(MarketSnapshot(null, listOf("1.21"), null, null)), fetch(fetcher))
        assertEquals(1, fetcher.requests.size)
    }

    @Test
    fun `a project with hundreds of versions asks for only the last twenty ids and ignores malformed ones`() {
        val all = (1..300).map { "v$it" } + "bad id\"]"
        val body = """{"versions":[${all.joinToString(",") { "\"" + it.replace("\"", "\\\"") + "\"" }}]}"""
        val fetcher = FakeFetcher().answerJson(project, body)

        fetch(fetcher)

        val asked = fetcher.requests.last().url
        assertEquals(20, Regex("%22v\\d+%22").findAll(asked).count())
        assertEquals(true, asked.contains("%22v281%22") && !asked.contains("%22v280%22") && asked.length < 400)
    }

    @Test
    fun `a malformed or wrongly shaped body is a failure`() {
        for (body in listOf("", "<html>", """{"not":"a list"}""", "[1,")) {
            assertEquals(FetchFailures.MALFORMED, fetch(FakeFetcher().answerJson(project, ids).answerJson(versions, body)), body)
        }
        assertEquals(FetchFailures.MALFORMED, fetch(FakeFetcher().answerJson(project, "[")))
    }

    @Test
    fun `either request failing fails the whole fetch`() {
        assertEquals(SourceResult.Failed("http 404"), fetch(FakeFetcher().answer(project, FetchResult.Status(404, null))))
        val listDown = FakeFetcher().answerFixture(project, "modrinth-project.json").answer(versions, FetchResult.TooLarge)
        assertEquals(SourceResult.Failed("answer too large"), fetch(listDown))
    }

    @Test
    fun `another source kind is unavailable and nothing is requested`() {
        val fetcher = FakeFetcher()

        assertIs<SourceResult.Unavailable>(runBlocking { ModrinthSource(fetcher).fetch(SourceRef.GitHub("a", "b")) })
        assertEquals(emptyList(), fetcher.requests)
    }
}
