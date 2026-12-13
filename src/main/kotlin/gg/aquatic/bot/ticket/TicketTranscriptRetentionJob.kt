package gg.aquatic.bot.ticket

import gg.aquatic.bot.schedule.ScheduledJob
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Duration
import kotlin.time.Duration as KotlinDuration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

/** Deletes stored transcripts older than [retentionDays]; transcripts are personal data and are not kept forever when an operator says so. */
class TicketTranscriptRetentionJob(
    private val transcripts: TranscriptStore,
    private val retentionDays: Int,
    private val clock: Clock = Clock.systemUTC(),
) : ScheduledJob {
    override val name: String = "ticket-transcript-retention"
    override val initialDelay: KotlinDuration = 2.minutes
    override val interval: KotlinDuration = 1.days

    private val logger = LoggerFactory.getLogger(TicketTranscriptRetentionJob::class.java)

    override suspend fun run() {
        val removed = transcripts.purgeBefore(clock.instant().minus(Duration.ofDays(retentionDays.toLong())))
        logger.info("Ticket transcript retention removed {} transcripts older than {} days", removed, retentionDays)
    }
}
