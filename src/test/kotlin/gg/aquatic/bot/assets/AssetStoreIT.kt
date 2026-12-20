package gg.aquatic.bot.assets

import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.punishment.PunishmentEndKind
import gg.aquatic.bot.punishment.PunishmentTable
import gg.aquatic.bot.punishment.PunishmentType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.jdbc.insert
import org.junit.jupiter.api.Tag
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Tag("integration")
class AssetStoreIT {
    private val fixture = AssetFixture()
    private val store = fixture.store
    private val member = 424242L

    private fun punish(type: PunishmentType, productId: Long?, expiresAt: Instant? = null, ended: Boolean = false, user: Long = member) {
        runBlocking {
            fixture.database.transaction {
                PunishmentTable.insert {
                    it[userDiscordId] = user
                    it[PunishmentTable.type] = type.name
                    it[PunishmentTable.productId] = productId
                    it[PunishmentTable.expiresAt] = expiresAt?.atOffset(ZoneOffset.UTC)
                    it[endedAt] = if (ended) Instant.now().atOffset(ZoneOffset.UTC) else null
                    it[endKind] = if (ended) PunishmentEndKind.PARDONED.name else null
                }
            }
        }
    }

    private suspend fun decisions(productId: Long? = null) =
        store.listFor(member, productId).associate { it.asset.id to it.decision(Instant.now()) }

    @Test
    fun `archiving twice answers unchanged the second time and records one entry`() = runBlocking {
        val asset = fixture.asset(fixture.product(), withFile = false)

        val first = store.archive(fixture.staff, fixture.reason, asset.id)
        val second = store.archive(fixture.staff, fixture.reason, asset.id)

        assertTrue(assertIs<AssetChange.Changed>(first).asset.archived)
        assertIs<AssetChange.Unchanged>(second)
        assertEquals(listOf("asset.create", "asset.archive"), fixture.history(asset.id).map { it.action.value })
        assertEquals(AssetChange.Missing, store.archive(fixture.staff, fixture.reason, 9999L))
    }

    @Test
    fun `restoring an archived asset puts it back with its file and grants and records one entry`() = runBlocking {
        val product = fixture.product()
        fixture.license(member, product)
        val asset = fixture.asset(product, AssetAccess.REVIEW_LOCKED, Marketplace.BUILTBYBIT)
        fixture.grants.grantFromReview(member, product, Marketplace.BUILTBYBIT)
        val before = store.get(asset.id)
        store.archive(fixture.staff, fixture.reason, asset.id)
        assertEquals(AssetPolicy.Decision.Hidden, store.candidate(member, asset.id)?.decision(Instant.now()))

        val restored = assertIs<AssetChange.Changed>(store.restore(fixture.staff, fixture.reason, asset.id)).asset

        assertNull(restored.archivedAt)
        assertEquals(before?.file, restored.file)
        assertEquals(before?.downloadCount, restored.downloadCount)
        assertEquals(AssetPolicy.Decision.Downloadable, store.candidate(member, asset.id)?.decision(Instant.now()))
        assertEquals(listOf("asset.create", "asset.upload", "asset.archive", "asset.restore"), fixture.history(asset.id).map { it.action.value })
    }

    @Test
    fun `restoring a live or unknown asset changes and records nothing`() = runBlocking {
        val asset = fixture.asset(fixture.product(), withFile = false)

        val live = store.restore(fixture.staff, fixture.reason, asset.id)

        assertIs<AssetChange.Unchanged>(live)
        assertEquals(AssetChange.Missing, store.restore(fixture.staff, fixture.reason, 9999L))
        assertEquals(listOf("asset.create"), fixture.history(asset.id).map { it.action.value })
    }

    @Test
    fun `completing a second upload supersedes the first and only one of two concurrent completes wins`() = runBlocking {
        val asset = fixture.asset(fixture.product(), withFile = false)
        val first = checkNotNull(store.beginUpload(asset.id, "assets/${asset.id}/one", "a.zip", 10, "a".repeat(64), "application/zip", fixture.later()))
        assertIs<UploadCompletion.Completed>(store.completeUpload(fixture.staff, fixture.reason, first.id))
        val second = checkNotNull(store.beginUpload(asset.id, "assets/${asset.id}/two", "b.zip", 20, "b".repeat(64), "application/zip", fixture.later()))

        val results = (1..2).map { async(Dispatchers.IO) { store.completeUpload(fixture.staff, fixture.reason, second.id) } }.awaitAll()

        assertEquals(1, results.count { it is UploadCompletion.Completed })
        assertEquals(1, results.count { it == UploadCompletion.NotPending })
        val completed = results.filterIsInstance<UploadCompletion.Completed>().single()
        assertEquals(first.id, completed.replaced?.id)
        assertEquals("assets/${asset.id}/two", completed.asset.file?.objectKey)
        assertEquals(AssetUploadState.SUPERSEDED, store.upload(first.id)?.state)
        assertEquals(AssetUploadState.DONE, store.upload(second.id)?.state)
        assertEquals(listOf("asset.create", "asset.upload", "asset.upload"), fixture.history(asset.id).map { it.action.value })
    }

    @Test
    fun `an expired or failed upload is never attached and an archived asset takes no upload`() = runBlocking {
        val asset = fixture.asset(fixture.product(), withFile = false)
        val expired = checkNotNull(store.beginUpload(asset.id, "assets/${asset.id}/late", "a.zip", 10, "a".repeat(64), "application/zip", Instant.now().minusSeconds(1)))
        val failed = checkNotNull(store.beginUpload(asset.id, "assets/${asset.id}/bad", "a.zip", 10, "a".repeat(64), "application/zip", fixture.later()))

        assertEquals(UploadCompletion.Expired, store.completeUpload(fixture.staff, fixture.reason, expired.id))
        assertTrue(store.failUpload(failed.id))
        assertEquals(UploadCompletion.NotPending, store.completeUpload(fixture.staff, fixture.reason, failed.id))
        assertEquals(UploadCompletion.Missing, store.completeUpload(fixture.staff, fixture.reason, 9999L))
        assertNull(store.get(asset.id)?.file)
        store.archive(fixture.staff, fixture.reason, asset.id)
        assertNull(store.beginUpload(asset.id, "assets/${asset.id}/x", "a.zip", 10, "a".repeat(64), "application/zip", fixture.later()))
        assertEquals(listOf("asset.create", "asset.archive"), fixture.history(asset.id).map { it.action.value })
    }

    @Test
    fun `an update records before and after, a repeat changes nothing and a lock without marketplace is refused`() = runBlocking {
        val asset = fixture.asset(fixture.product(), AssetAccess.REVIEW_LOCKED, Marketplace.BUILTBYBIT, withFile = false)

        val opened = assertIs<AssetChange.Changed>(store.update(fixture.staff, fixture.reason, asset.id, AssetPatch(access = AssetAccess.OPEN)))
        val again = store.update(fixture.staff, fixture.reason, asset.id, AssetPatch(access = AssetAccess.OPEN, title = asset.title))
        val noMarketplace = store.update(fixture.staff, fixture.reason, asset.id, AssetPatch(access = AssetAccess.REVIEW_LOCKED))
        val openWithMarketplace = store.update(fixture.staff, fixture.reason, asset.id, AssetPatch(unlockMarketplace = Marketplace.POLYMART))

        assertNull(opened.asset.unlockMarketplace)
        assertIs<AssetChange.Unchanged>(again)
        assertEquals(AssetChange.Inconsistent, noMarketplace)
        assertEquals(AssetChange.Inconsistent, openWithMarketplace)
        val entries = fixture.history(asset.id)
        assertEquals(listOf("asset.create", "asset.update"), entries.map { it.action.value })
        assertEquals("BUILTBYBIT", entries[1].before?.values?.get("unlock_marketplace"))
        assertNull(entries[1].after?.values?.get("unlock_marketplace"))
    }

    @Test
    fun `listing gives a member the assets of their products with the policy inputs and no archived or file-less asset`() = runBlocking {
        val crates = fixture.product("crates")
        val tags = fixture.product("tags")
        fixture.license(member, crates)
        val open = fixture.asset(crates)
        val locked = fixture.asset(crates, AssetAccess.REVIEW_LOCKED, Marketplace.BUILTBYBIT)
        val archived = fixture.asset(crates)
        store.archive(fixture.staff, fixture.reason, archived.id)
        fixture.asset(crates, withFile = false)
        fixture.asset(tags)

        val decisions = decisions()

        assertEquals(setOf(open.id, locked.id), decisions.keys)
        assertEquals(AssetPolicy.Decision.Downloadable, decisions[open.id])
        assertEquals(AssetPolicy.Decision.Locked(Marketplace.BUILTBYBIT), decisions[locked.id])
        assertEquals(emptyList(), store.listFor(777L))
        assertEquals(emptyList(), store.listFor(member, tags))
        assertEquals(listOf(open.id, locked.id), store.listFor(member, crates).map { it.asset.id })
    }

    @Test
    fun `a grant unlocks a locked asset of the product only`() = runBlocking {
        val crates = fixture.product("crates")
        val tags = fixture.product("tags")
        fixture.license(member, crates)
        fixture.license(member, tags)
        val lockedCrates = fixture.asset(crates, AssetAccess.REVIEW_LOCKED, Marketplace.BUILTBYBIT)
        val lockedTags = fixture.asset(tags, AssetAccess.REVIEW_LOCKED, Marketplace.BUILTBYBIT)
        fixture.grants.grantFromReview(member, crates, Marketplace.BUILTBYBIT)

        val decisions = decisions()

        assertEquals(AssetPolicy.Decision.Downloadable, decisions[lockedCrates.id])
        assertEquals(AssetPolicy.Decision.Locked(Marketplace.BUILTBYBIT), decisions[lockedTags.id])
        assertEquals(AssetPolicy.Decision.Downloadable, store.candidate(member, lockedCrates.id)?.decision(Instant.now()))
        assertNull(store.candidate(member, 9999L))
    }

    @Test
    fun `an active suspension or blacklist hides the assets of its product, or of all when it has none, until it ends or lapses`() = runBlocking {
        val crates = fixture.product("crates")
        val tags = fixture.product("tags")
        fixture.license(member, crates)
        fixture.license(member, tags)
        val cratesAsset = fixture.asset(crates)
        val tagsAsset = fixture.asset(tags)
        assertEquals(setOf(cratesAsset.id, tagsAsset.id), decisions().filterValues { it == AssetPolicy.Decision.Downloadable }.keys)

        punish(PunishmentType.WARN, null)
        punish(PunishmentType.MUTE, crates)
        punish(PunishmentType.BLACKLIST, crates, ended = true)
        punish(PunishmentType.LICENSE_SUSPEND, crates, expiresAt = Instant.now().minusSeconds(60))
        punish(PunishmentType.BLACKLIST, crates, user = 999L)
        assertEquals(2, decisions().values.count { it == AssetPolicy.Decision.Downloadable }, "warn, mute, ended, lapsed and foreign punishments block nothing")

        punish(PunishmentType.LICENSE_SUSPEND, crates, expiresAt = Instant.now().plusSeconds(3600))
        assertEquals(AssetPolicy.Decision.Hidden, decisions()[cratesAsset.id])
        assertEquals(AssetPolicy.Decision.Downloadable, decisions()[tagsAsset.id])
        assertEquals(AssetPolicy.Decision.Hidden, store.candidate(member, cratesAsset.id)?.decision(Instant.now()))

        punish(PunishmentType.BLACKLIST, null)
        assertTrue(decisions().values.all { it == AssetPolicy.Decision.Hidden })
    }

    @Test
    fun `the staff list counts the live grants that open each asset and pages newest first`() = runBlocking {
        val crates = fixture.product("crates")
        val locked = fixture.asset(crates, AssetAccess.REVIEW_LOCKED, Marketplace.BUILTBYBIT)
        val open = fixture.asset(crates)
        fixture.grants.grantFromReview(member, crates, Marketplace.BUILTBYBIT)
        fixture.grants.grantStaff(fixture.staff, fixture.reason, 5L, crates, locked.id)
        store.archive(fixture.staff, fixture.reason, open.id)

        val all = store.staffList(AssetFilter(productId = crates))

        assertEquals(listOf(open.id, locked.id), all.map { it.asset.id })
        assertEquals(listOf(0L, 2L), all.map { it.activeGrants })
        assertEquals(listOf(locked.id), store.staffList(AssetFilter(archived = false)).map { it.asset.id })
        assertEquals(listOf(locked.id), store.staffList(AssetFilter(before = open.id, limit = 1)).map { it.asset.id })
    }

    @Test
    fun `the staff list filters by kind and by access, alone and with product, archived and paging`() = runBlocking {
        val crates = fixture.product("crates")
        val other = fixture.product("other")
        val open = fixture.asset(crates)
        val locked = fixture.asset(crates, AssetAccess.REVIEW_LOCKED, Marketplace.BUILTBYBIT)
        val foreign = fixture.asset(other, AssetAccess.REVIEW_LOCKED, Marketplace.POLYMART)
        val model = store.create(fixture.staff, fixture.reason, AssetInput(crates, "Model", kind = AssetKind.MODEL, access = AssetAccess.OPEN))
        store.archive(fixture.staff, fixture.reason, locked.id)

        fun ids(filter: AssetFilter) = runBlocking { store.staffList(filter).map { it.asset.id } }

        assertEquals(listOf(model.id), ids(AssetFilter(kind = AssetKind.MODEL)))
        assertEquals(listOf(foreign.id, locked.id), ids(AssetFilter(access = AssetAccess.REVIEW_LOCKED)))
        assertEquals(listOf(locked.id), ids(AssetFilter(productId = crates, access = AssetAccess.REVIEW_LOCKED)))
        assertEquals(listOf(foreign.id), ids(AssetFilter(access = AssetAccess.REVIEW_LOCKED, archived = false)))
        assertEquals(listOf(model.id, open.id), ids(AssetFilter(kind = null, access = AssetAccess.OPEN)))
        assertEquals(listOf(open.id), ids(AssetFilter(kind = AssetKind.CONFIG, access = AssetAccess.OPEN, before = model.id)))
        assertEquals(listOf(foreign.id), ids(AssetFilter(access = AssetAccess.REVIEW_LOCKED, limit = 1)))
    }

    @Test
    fun `a review grant counts only for the assets locked to its marketplace and a staff product grant for all`() = runBlocking {
        val crates = fixture.product("crates")
        val bbb = fixture.asset(crates, AssetAccess.REVIEW_LOCKED, Marketplace.BUILTBYBIT)
        val polymart = fixture.asset(crates, AssetAccess.REVIEW_LOCKED, Marketplace.POLYMART)
        fixture.grants.grantFromReview(member, crates, Marketplace.BUILTBYBIT)

        assertEquals(listOf(0L, 1L), store.staffList(AssetFilter(productId = crates)).map { it.activeGrants })

        fixture.grants.grantStaff(fixture.staff, fixture.reason, 5L, crates, null)

        val counts = store.staffList(AssetFilter(productId = crates)).associate { it.asset.id to it.activeGrants }
        assertEquals(mapOf(bbb.id to 2L, polymart.id to 1L), counts)
    }
}
