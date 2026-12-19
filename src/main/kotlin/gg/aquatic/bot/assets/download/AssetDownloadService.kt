package gg.aquatic.bot.assets.download

import gg.aquatic.bot.assets.AssetDownloadTable
import gg.aquatic.bot.assets.AssetPolicy
import gg.aquatic.bot.assets.AssetStore
import gg.aquatic.bot.assets.AssetTable
import gg.aquatic.bot.assets.storage.AssetStorage
import gg.aquatic.bot.http.RateLimiter
import gg.aquatic.bot.persistence.Database
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Clock
import java.time.Duration
import java.time.ZoneOffset
import java.util.UUID
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.toKotlinUuid

/**
 * Hands out a presigned download link to a member the policy lets download the asset now. The policy is decided afresh on
 * every call. Each link is one `asset_downloads` row whose id is signed into the URL; the link is signed without touching
 * the network, so no transaction waits on storage. Limited to [PER_MEMBER] links per member per [MEMBER_WINDOW_MILLIS]
 * and [PER_MINUTE] overall.
 */
@OptIn(ExperimentalUuidApi::class)
class AssetDownloadService(
    private val database: Database,
    private val assets: AssetStore,
    private val storage: AssetStorage,
    private val linkTtl: Duration,
    private val clock: Clock = Clock.systemUTC(),
    private val perMember: RateLimiter = RateLimiter(clock, PER_MEMBER, Int.MAX_VALUE, windowMillis = MEMBER_WINDOW_MILLIS),
    private val overall: RateLimiter = RateLimiter(clock, PER_MINUTE, PER_MINUTE),
) {
    suspend fun mint(member: Long, assetId: Long): DownloadResult {
        val candidate = assets.candidate(member, assetId) ?: return DownloadResult.Refused
        when (val decision = candidate.decision(clock.instant())) {
            AssetPolicy.Decision.Hidden -> return DownloadResult.Refused
            is AssetPolicy.Decision.Locked -> return DownloadResult.Locked(decision.marketplace)
            AssetPolicy.Decision.Downloadable -> Unit
        }
        val file = candidate.asset.file ?: return DownloadResult.Refused
        val downloadId = UUID.randomUUID()
        val uri = storage.downloadUrl(file.objectKey, file.name, downloadId, linkTtl) ?: return DownloadResult.Unavailable
        if (!perMember.allow(member.toString()) || !overall.allow(OVERALL_KEY)) return DownloadResult.RateLimited

        val expiresAt = clock.instant().plus(linkTtl)
        database.transaction {
            AssetDownloadTable.insert {
                it[id] = downloadId.toKotlinUuid()
                it[AssetDownloadTable.assetId] = assetId
                it[AssetDownloadTable.memberDiscordId] = member
                it[AssetDownloadTable.expiresAt] = expiresAt.atOffset(ZoneOffset.UTC)
            }
            AssetTable.update({ AssetTable.id eq assetId }) { it[downloadCount] = downloadCount + 1 }
        }
        return DownloadResult.Link(uri, expiresAt)
    }

    companion object {
        const val PER_MEMBER = 10
        const val MEMBER_WINDOW_MILLIS = 600_000L
        const val PER_MINUTE = 120
        private const val OVERALL_KEY = "downloads"
    }
}
