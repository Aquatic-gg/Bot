package gg.aquatic.bot.stats.source

import gg.aquatic.bot.stats.fetch.FetchRequest
import gg.aquatic.bot.stats.fetch.FetchResult
import gg.aquatic.bot.stats.fetch.Fetcher

/** Answers by exact URL, records every request, and fails a URL nobody scripted so a stray request cannot pass unseen. */
class FakeFetcher : Fetcher {
    val requests = mutableListOf<FetchRequest>()
    private val answers = mutableMapOf<String, FetchResult>()

    fun answer(url: String, result: FetchResult) = apply { answers[url] = result }

    fun answerJson(url: String, json: String) = answer(url, ok(json.toByteArray()))

    fun answerFixture(url: String, fixture: String) =
        answer(url, ok(checkNotNull(javaClass.getResourceAsStream("/stats/$fixture")) { "missing fixture $fixture" }.use { it.readBytes() }))

    override suspend fun fetch(request: FetchRequest): FetchResult {
        requests += request
        return answers[request.url] ?: FetchResult.Failed("UnscriptedRequest")
    }

    private fun ok(body: ByteArray) = FetchResult.Ok(200, body, emptyMap())
}
