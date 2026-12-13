package gg.aquatic.bot.stats.source

import gg.aquatic.bot.stats.fetch.FetchResult

/** Turns the fetches that did not bring a body into the failure a source reports. */
internal object FetchFailures {
    private const val MAX_REASON = 64

    fun of(result: FetchResult): SourceResult.Failed = when (result) {
        is FetchResult.Ok -> SourceResult.Failed("unexpected answer")
        is FetchResult.Status -> SourceResult.Failed("http ${result.code}", result.retryAfter)
        is FetchResult.Refused -> SourceResult.Failed("refused: ${result.reason}".take(MAX_REASON))
        FetchResult.TooLarge -> SourceResult.Failed("answer too large")
        FetchResult.Timeout -> SourceResult.Failed("timeout")
        is FetchResult.Failed -> SourceResult.Failed("error ${result.exceptionClass}".take(MAX_REASON))
    }

    val MALFORMED = SourceResult.Failed("malformed answer")
}
