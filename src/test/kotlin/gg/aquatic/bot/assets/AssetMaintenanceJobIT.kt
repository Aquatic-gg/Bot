package gg.aquatic.bot.assets

import gg.aquatic.bot.assets.storage.AssetStorage
import gg.aquatic.bot.assets.storage.StoredCheck
import gg.aquatic.bot.assets.storage.UploadTarget
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.Tag
import java.net.URI
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.toKotlinUuid

@Tag("integration")
@OptIn(ExperimentalUuidApi::class)
class AssetMaintenanceJobIT {
    private val fixture = AssetFixture()
    private val now = Instant.now()
    private val storage = RecordingStorage()
    private val job = AssetMaintenanceJob(fixture.database, storage, Clock.fixed(now, ZoneOffset.UTC))

    private class RecordingStorage : AssetStorage {
        val deleted = mutableListOf<String>()
        val failing = mutableSetOf<String>()

        override suspend fun uploadTarget(key: String, size: Long, sha256: String, contentType: String, ttl: Duration): UploadTarget? = null
        override suspend fun verify(key: String, size: Long, sha256: String): StoredCheck = StoredCheck.MISSING
        override fun downloadUrl(key: String, fileName: String, downloadId: UUID, ttl: Duration): URI? = null

        override suspend fun delete(key: String): Boolean {
            if (key in failing) return false
            deleted += key
            return true
        }
    }

    private suspend fun upload(assetId: Long, state: AssetUploadState, expiresAt: Instant, supersededAt: Instant? = null): Pair<Long, String> {
        val key = "assets/$assetId/${UUID.randomUUID()}"
        val id = fixture.database.transaction {
            AssetUploadTable.insert {
                it[AssetUploadTable.assetId] = assetId
                it[objectKey] = key
                it[fileName] = "a.zip"
                it[sizeBytes] = 10
                it[sha256] = "a".repeat(64)
                it[contentType] = "application/zip"
                it[AssetUploadTable.state] = state.name
                it[AssetUploadTable.expiresAt] = expiresAt.atOffset(ZoneOffset.UTC)
                it[AssetUploadTable.supersededAt] = supersededAt?.atOffset(ZoneOffset.UTC)
            }[AssetUploadTable.id]
        }
        return id to key
    }

    private suspend fun stateOf(id: Long): String? = fixture.database.transaction {
        AssetUploadTable.selectAll().where { AssetUploadTable.id eq id }.singleOrNull()?.get(AssetUploadTable.state)
    }

    @Test
    fun `an expired pending upload is failed and its object deleted while a live one is left alone`() = runBlocking {
        val asset = fixture.asset(fixture.product(), withFile = false)
        val (expired, expiredKey) = upload(asset.id, AssetUploadState.PENDING, now.minusSeconds(1))
        val (live, liveKey) = upload(asset.id, AssetUploadState.PENDING, now.plusSeconds(600))

        job.run()

        assertEquals("FAILED", stateOf(expired))
        assertEquals("PENDING", stateOf(live))
        assertTrue(expiredKey in storage.deleted)
        assertTrue(liveKey !in storage.deleted)
    }

    @Test
    fun `a failed object delete keeps the upload pending for the next run`() = runBlocking {
        val asset = fixture.asset(fixture.product(), withFile = false)
        val (id, key) = upload(asset.id, AssetUploadState.PENDING, now.minusSeconds(1))
        storage.failing += key

        job.run()
        assertEquals("PENDING", stateOf(id))

        storage.failing.clear()
        job.run()
        assertEquals("FAILED", stateOf(id))
        assertTrue(key in storage.deleted)
    }

    @Test
    fun `a superseded file is deleted only after its grace hour`() = runBlocking {
        val asset = fixture.asset(fixture.product(), withFile = false)
        val (old, oldKey) = upload(asset.id, AssetUploadState.SUPERSEDED, now.minusSeconds(7200), supersededAt = now.minus(Duration.ofMinutes(61)))
        val (recent, recentKey) = upload(asset.id, AssetUploadState.SUPERSEDED, now.minusSeconds(7200), supersededAt = now.minus(Duration.ofMinutes(59)))

        job.run()

        assertEquals(null, stateOf(old))
        assertEquals("SUPERSEDED", stateOf(recent))
        assertTrue(oldKey in storage.deleted)
        assertTrue(recentKey !in storage.deleted)
    }

    @Test
    fun `download records older than 30 days are dropped`() = runBlocking {
        val asset = fixture.asset(fixture.product(), withFile = false)
        val old = UUID.randomUUID()
        val recent = UUID.randomUUID()
        suspend fun insert(id: UUID, mintedAt: Instant) = fixture.database.transaction {
            AssetDownloadTable.insert {
                it[AssetDownloadTable.id] = id.toKotlinUuid()
                it[assetId] = asset.id
                it[memberDiscordId] = 77L
                it[AssetDownloadTable.mintedAt] = mintedAt.atOffset(ZoneOffset.UTC)
                it[expiresAt] = mintedAt.plusSeconds(300).atOffset(ZoneOffset.UTC)
            }
        }
        insert(old, now.minus(Duration.ofDays(31)))
        insert(recent, now.minus(Duration.ofDays(29)))

        job.run()

        val left = fixture.database.transaction { AssetDownloadTable.selectAll().map { it[AssetDownloadTable.id] } }
        assertTrue(recent.toKotlinUuid() in left)
        assertTrue(old.toKotlinUuid() !in left)
    }
}
