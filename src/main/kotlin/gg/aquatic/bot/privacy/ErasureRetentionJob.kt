package gg.aquatic.bot.privacy

import gg.aquatic.bot.schedule.ScheduledJob
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days

internal class ErasureRetentionJob(private val erasure: ErasureService) : ScheduledJob {
    override val name: String = "erasure-retention"
    override val interval: Duration = 1.days

    override suspend fun run() {
        erasure.purgeExpired()
    }
}
