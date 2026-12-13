package gg.aquatic.bot.stats.fetch

/** The seam the sources fetch through; production uses [GuardedFetcher], tests a fake. */
fun interface Fetcher {
    suspend fun fetch(request: FetchRequest): FetchResult
}
