package gg.aquatic.bot.stats.fetch

import kotlin.time.Duration

/** What a guarded fetch came to. It never throws; every way a request can go wrong is a value. */
sealed interface FetchResult {
    /** A 2xx answer whose body fit the limit; [headers] holds only the lower-cased names listed in [GuardedFetcher.KEPT_HEADERS]. */
    class Ok(val status: Int, val body: ByteArray, val headers: Map<String, String>) : FetchResult

    /** Any other status; [retryAfter] is how long the host asked to be left alone, or the remaining pause when it was not asked at all. */
    data class Status(val code: Int, val retryAfter: Duration?) : FetchResult

    /** The request was never sent, or stopped at a redirect, because it left the rules; [reason] names which and holds no URL. */
    data class Refused(val reason: String) : FetchResult

    data object TooLarge : FetchResult

    data object Timeout : FetchResult

    data class Failed(val exceptionClass: String) : FetchResult
}
