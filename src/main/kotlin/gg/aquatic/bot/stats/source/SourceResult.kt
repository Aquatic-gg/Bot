package gg.aquatic.bot.stats.source

import kotlin.time.Duration

/** What asking a source came to. A reason is short text safe for a log line and a database column; it holds no URL. */
sealed interface SourceResult<out T> {
    data class Ok<out T>(val value: T) : SourceResult<T>

    /** The source has nothing to say for this product, and asking again will not change that soon. */
    data class Unavailable(val reason: String) : SourceResult<Nothing>

    /** The request failed or the answer made no sense; [retryAfter] is how long the provider asked to be left alone. */
    data class Failed(val reason: String, val retryAfter: Duration? = null) : SourceResult<Nothing>
}
