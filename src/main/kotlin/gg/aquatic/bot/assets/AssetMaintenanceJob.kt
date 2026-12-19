package gg.aquatic.bot.assets

import gg.aquatic.bot.assets.storage.AssetStorage
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.schedule.ScheduledJob
import kotlinx.coroutines.CancellationException
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.update
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Duration
import java.time.ZoneOffset
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/**
 * Hourly housekeeping of the asset files: an upload target that was never completed is failed and its object removed, a
 * replaced file is removed once every link to it has expired (links live at most 15 minutes), and download records that only
 * exist to bind a link are dropped after [DOWNLOAD_RETENTION]. Storage is only called outside transactions; a failed delete
 * leaves the row in place and the next run tries again.
 */
class AssetMaintenanceJob(
    private val database: Database,
    private val storage: AssetStorage,
    private val clock: Clock = Clock.systemUTC(),
) : ScheduledJob {
    override val name = "asset-maintenance"
    override val initialDelay = 2.minutes
    override val interval = 1.hours

    private val logger = LoggerFactory.getLogger(AssetMaintenanceJob::class.java)

    override suspend fun run() {
        step("expired uploads") { failExpiredUploads() }
        step("superseded files") { removeSupersededFiles() }
        step("download records") { dropOldDownloads() }
    }

    private suspend fun step(what: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger.warn("Asset maintenance of {} failed, retrying on the next run", what, failure)
        }
    }

    private suspend fun failExpiredUploads() {
        val now = clock.instant().atOffset(ZoneOffset.UTC)
        val due = database.transaction {
            AssetUploadTable.select(AssetUploadTable.id, AssetUploadTable.objectKey)
                .where { (AssetUploadTable.state eq AssetUploadState.PENDING.name) and (AssetUploadTable.expiresAt lessEq now) }
                .limit(BATCH_SIZE)
                .map { it[AssetUploadTable.id] to it[AssetUploadTable.objectKey] }
        }
        var failed = 0
        for ((id, key) in due) {
            if (!storage.delete(key)) {
                logger.warn("Object of expired upload {} could not be deleted, retrying on the next run", id)
                continue
            }
            val changed = database.transaction {
                AssetUploadTable.update({ (AssetUploadTable.id eq id) and (AssetUploadTable.state eq AssetUploadState.PENDING.name) }) {
                    it[state] = AssetUploadState.FAILED.name
                } > 0
            }
            if (changed) failed++
        }
        if (failed > 0) logger.info("Failed {} expired asset uploads", failed)
    }

    private suspend fun removeSupersededFiles() {
        val cutoff = clock.instant().minus(SUPERSEDED_GRACE).atOffset(ZoneOffset.UTC)
        val due = database.transaction {
            AssetUploadTable.select(AssetUploadTable.id, AssetUploadTable.objectKey)
                .where { (AssetUploadTable.state eq AssetUploadState.SUPERSEDED.name) and (AssetUploadTable.supersededAt lessEq cutoff) }
                .limit(BATCH_SIZE)
                .map { it[AssetUploadTable.id] to it[AssetUploadTable.objectKey] }
        }
        var removed = 0
        for ((id, key) in due) {
            if (!storage.delete(key)) {
                logger.warn("Superseded file of upload {} could not be deleted, retrying on the next run", id)
                continue
            }
            database.transaction {
                AssetUploadTable.deleteWhere { (AssetUploadTable.id eq id) and (AssetUploadTable.state eq AssetUploadState.SUPERSEDED.name) }
            }
            removed++
        }
        if (removed > 0) logger.info("Removed {} superseded asset files", removed)
    }

    private suspend fun dropOldDownloads() {
        val cutoff = clock.instant().minus(DOWNLOAD_RETENTION).atOffset(ZoneOffset.UTC)
        val dropped = database.transaction { AssetDownloadTable.deleteWhere { AssetDownloadTable.mintedAt less cutoff } }
        if (dropped > 0) logger.info("Dropped {} asset download records older than {} days", dropped, DOWNLOAD_RETENTION.toDays())
    }

    companion object {
        val SUPERSEDED_GRACE: Duration = Duration.ofHours(1)
        val DOWNLOAD_RETENTION: Duration = Duration.ofDays(30)
        private const val BATCH_SIZE = 100
    }
}
