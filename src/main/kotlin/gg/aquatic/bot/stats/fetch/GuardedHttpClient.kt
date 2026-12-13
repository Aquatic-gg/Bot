package gg.aquatic.bot.stats.fetch

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO

/** The client [GuardedFetcher] needs: redirects are its to follow, and a failing status is a value, not an exception. */
object GuardedHttpClient {
    fun create(): HttpClient = HttpClient(CIO) {
        followRedirects = false
        expectSuccess = false
    }
}
