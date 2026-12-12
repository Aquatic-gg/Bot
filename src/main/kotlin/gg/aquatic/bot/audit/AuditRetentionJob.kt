package gg.aquatic.bot.audit

import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.schedule.ScheduledJob
import org.slf4j.LoggerFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

/** Removes audit entries older than [retentionDays] through the one database function allowed to delete them. */
class AuditRetentionJob(private val database: Database, private val retentionDays: Int) : ScheduledJob {
    override val name: String = "audit-retention"
    override val initialDelay: Duration = 1.minutes
    override val interval: Duration = 1.days

    private val logger = LoggerFactory.getLogger(AuditRetentionJob::class.java)

    override suspend fun run() {
        val removed = database.transaction {
            exec("SELECT audit_log_purge($retentionDays)") { rs -> rs.next(); rs.getLong(1) } ?: error("audit_log_purge returned nothing")
        }
        logger.info("Audit retention removed {} entries older than {} days", removed, retentionDays)
    }
}
