package gg.aquatic.bot.expiry

import java.time.Duration

/** The notices of one license expiry. [lead] is how long before `expires_at` a warning is due; the expiry itself has none. */
enum class NoticeKind(val lead: Duration?) {
    WARN_7D(Duration.ofDays(7)),
    WARN_1D(Duration.ofDays(1)),
    EXPIRED(null),
    ;

    companion object {
        /** The warnings, the longest lead first. */
        val WARNINGS: List<NoticeKind> = listOf(WARN_7D, WARN_1D)
    }
}
