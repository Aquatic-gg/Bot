package gg.aquatic.bot.release

import gg.aquatic.bot.schedule.ScheduledJob
import java.time.Clock
import java.time.Duration as JavaDuration
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * Hands the claims that were never posted back to the announcer: after a failed post, a full queue or a restart.
 * A claim gets [MAX_ATTEMPTS] failed attempts, then it is left for a person to look at.
 */
class ReleaseRetryJob(
    private val claims: ReleaseClaims,
    private val announcer: ReleaseAnnouncer,
    private val clock: Clock,
) : ScheduledJob {
    override val name = "release-retry"
    override val initialDelay: Duration = 1.minutes
    override val interval: Duration = 5.minutes

    override suspend fun run() {
        claims.pending(clock.instant().minus(SETTLE), MAX_ATTEMPTS).forEach { announcer.enqueue(it) }
    }

    companion object {
        const val MAX_ATTEMPTS = 5
        private val SETTLE: JavaDuration = JavaDuration.ofMinutes(1)
    }
}
