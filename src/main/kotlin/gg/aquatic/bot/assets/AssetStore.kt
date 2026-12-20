package gg.aquatic.bot.assets

import gg.aquatic.bot.assets.grant.AssetGrantTable
import gg.aquatic.bot.assets.grant.AssetGrants
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditAction
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.audit.Snapshot
import gg.aquatic.bot.license.LicenseStore
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.product.Marketplace
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.javatime.CurrentTimestampWithTimeZone
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * The asset catalog. Every change locks the asset row and is audited in the same transaction with the asset as target;
 * a change that finds nothing to change records nothing. Storage IO is the caller's, outside these transactions.
 */
class AssetStore(
    private val database: Database,
    private val audited: AuditedTransactions,
    private val licenses: LicenseStore,
    private val grants: AssetGrants,
    private val clock: Clock = Clock.systemUTC(),
) {
    /** [AssetInput.productId] must name an existing product; the database refuses any other. */
    suspend fun create(actor: Actor, reason: Reason, input: AssetInput): Asset =
        audited.write(actor, reason) { scope ->
            scope.tx.run {
                val id = AssetTable.insert {
                    it[productId] = input.productId
                    it[title] = input.title
                    it[description] = input.description
                    it[version] = input.version
                    it[kind] = input.kind.name
                    it[access] = input.access.name
                    it[unlockMarketplace] = input.unlockMarketplace?.name
                }[AssetTable.id]
                val created = load(id)
                scope.record(CREATE, target(id), after = Snapshot(created.fields()))
                created
            }
        }

    suspend fun update(actor: Actor, reason: Reason, id: Long, patch: AssetPatch): AssetChange =
        audited.write(actor, reason) { scope ->
            scope.tx.run {
                val current = lock(id)
                if (current == null) {
                    scope.noChange()
                    return@run AssetChange.Missing
                }
                val access = patch.access ?: current.access
                val marketplace = when {
                    access == AssetAccess.OPEN -> null
                    else -> patch.unlockMarketplace ?: current.unlockMarketplace
                }
                if ((access == AssetAccess.REVIEW_LOCKED) != (marketplace != null) ||
                    (access == AssetAccess.OPEN && patch.unlockMarketplace != null)
                ) {
                    scope.noChange()
                    return@run AssetChange.Inconsistent
                }
                val next = current.copy(
                    title = patch.title ?: current.title,
                    description = patch.description ?: current.description,
                    version = patch.version ?: current.version,
                    kind = patch.kind ?: current.kind,
                    access = access,
                    unlockMarketplace = marketplace,
                )
                if (next.fields() == current.fields()) {
                    scope.noChange()
                    return@run AssetChange.Unchanged(current)
                }
                AssetTable.update({ AssetTable.id eq id }) {
                    it[title] = next.title
                    it[description] = next.description
                    it[version] = next.version
                    it[kind] = next.kind.name
                    it[AssetTable.access] = next.access.name
                    it[unlockMarketplace] = next.unlockMarketplace?.name
                    it[updatedAt] = CurrentTimestampWithTimeZone
                }
                scope.record(UPDATE, target(id), Snapshot(current.fields()), Snapshot(next.fields()))
                AssetChange.Changed(load(id))
            }
        }

    /** Archiving twice changes nothing and records nothing. The file stays, so staff can still see what was published. */
    suspend fun archive(actor: Actor, reason: Reason, id: Long): AssetChange =
        audited.write(actor, reason) { scope ->
            scope.tx.run {
                val current = lock(id)
                if (current == null) {
                    scope.noChange()
                    return@run AssetChange.Missing
                }
                if (current.archived) {
                    scope.noChange()
                    return@run AssetChange.Unchanged(current)
                }
                AssetTable.update({ AssetTable.id eq id }) {
                    it[archivedAt] = CurrentTimestampWithTimeZone
                    it[updatedAt] = CurrentTimestampWithTimeZone
                }
                val archived = load(id)
                scope.record(ARCHIVE, target(id), Snapshot(mapOf("archived" to "false")), Snapshot(mapOf("archived" to "true")))
                AssetChange.Changed(archived)
            }
        }

    /** Restoring a live asset changes nothing and records nothing. The file, the grants and the download count stay as archiving left them. */
    suspend fun restore(actor: Actor, reason: Reason, id: Long): AssetChange =
        audited.write(actor, reason) { scope ->
            scope.tx.run {
                val current = lock(id)
                if (current == null) {
                    scope.noChange()
                    return@run AssetChange.Missing
                }
                if (!current.archived) {
                    scope.noChange()
                    return@run AssetChange.Unchanged(current)
                }
                AssetTable.update({ AssetTable.id eq id }) {
                    it[archivedAt] = null
                    it[updatedAt] = CurrentTimestampWithTimeZone
                }
                val restored = load(id)
                scope.record(RESTORE, target(id), Snapshot(mapOf("archived" to "true")), Snapshot(mapOf("archived" to "false")))
                AssetChange.Changed(restored)
            }
        }

    /**
     * Notes a file transfer the asset's target was handed out for. It changes no data a member can see, so it is not
     * audited; the attach is. Null when the asset does not exist or is archived.
     */
    suspend fun beginUpload(
        assetId: Long,
        objectKey: String,
        fileName: String,
        sizeBytes: Long,
        sha256: String,
        contentType: String,
        expiresAt: Instant,
    ): AssetUpload? = database.transaction {
        val asset = AssetTable.selectAll().where { AssetTable.id eq assetId }.forUpdate().singleOrNull()
        if (asset == null || asset[AssetTable.archivedAt] != null) return@transaction null
        val id = AssetUploadTable.insert {
            it[AssetUploadTable.assetId] = assetId
            it[AssetUploadTable.objectKey] = objectKey
            it[AssetUploadTable.fileName] = fileName
            it[AssetUploadTable.sizeBytes] = sizeBytes
            it[AssetUploadTable.sha256] = sha256
            it[AssetUploadTable.contentType] = contentType
            it[state] = AssetUploadState.PENDING.name
            it[AssetUploadTable.expiresAt] = expiresAt.atOffset(ZoneOffset.UTC)
        }[AssetUploadTable.id]
        AssetUploadTable.selectAll().where { AssetUploadTable.id eq id }.single().toUpload()
    }

    suspend fun upload(uploadId: Long): AssetUpload? = database.transaction {
        AssetUploadTable.selectAll().where { AssetUploadTable.id eq uploadId }.singleOrNull()?.toUpload()
    }

    /** Marks a pending upload failed, for a file that did not match what was declared; false when it was not pending. */
    suspend fun failUpload(uploadId: Long): Boolean = database.transaction {
        AssetUploadTable.update({ (AssetUploadTable.id eq uploadId) and (AssetUploadTable.state eq AssetUploadState.PENDING.name) }) {
            it[state] = AssetUploadState.FAILED.name
        } > 0
    }

    /**
     * Attaches the verified file of [uploadId] to its asset and supersedes the file it replaces. The upload row is locked,
     * so of two concurrent completes exactly one succeeds. The caller verified the object beforehand.
     */
    suspend fun completeUpload(actor: Actor, reason: Reason, uploadId: Long): UploadCompletion =
        audited.write(actor, reason) { scope ->
            scope.tx.run {
                val upload = AssetUploadTable.selectAll().where { AssetUploadTable.id eq uploadId }.forUpdate().singleOrNull()?.toUpload()
                if (upload == null) {
                    scope.noChange()
                    return@run UploadCompletion.Missing
                }
                if (upload.state != AssetUploadState.PENDING) {
                    scope.noChange()
                    return@run UploadCompletion.NotPending
                }
                val now = clock.instant()
                if (!upload.expiresAt.isAfter(now)) {
                    scope.noChange()
                    return@run UploadCompletion.Expired
                }
                val asset = checkNotNull(lock(upload.assetId)) { "Asset ${upload.assetId} of upload $uploadId is missing" }
                val replaced = asset.file?.let { previous ->
                    AssetUploadTable.selectAll()
                        .where {
                            (AssetUploadTable.assetId eq asset.id) and (AssetUploadTable.objectKey eq previous.objectKey) and
                                (AssetUploadTable.state eq AssetUploadState.DONE.name)
                        }
                        .forUpdate().singleOrNull()?.toUpload()
                }
                if (replaced != null) {
                    AssetUploadTable.update({ AssetUploadTable.id eq replaced.id }) {
                        it[state] = AssetUploadState.SUPERSEDED.name
                        it[supersededAt] = now.atOffset(ZoneOffset.UTC)
                    }
                }
                AssetUploadTable.update({ AssetUploadTable.id eq uploadId }) { it[state] = AssetUploadState.DONE.name }
                AssetTable.update({ AssetTable.id eq asset.id }) {
                    it[objectKey] = upload.objectKey
                    it[fileName] = upload.fileName
                    it[sizeBytes] = upload.sizeBytes
                    it[sha256] = upload.sha256
                    it[updatedAt] = CurrentTimestampWithTimeZone
                }
                scope.record(
                    UPLOAD,
                    target(asset.id),
                    before = asset.file?.let { Snapshot(it.fields()) },
                    after = Snapshot(AssetFile(upload.objectKey, upload.fileName, upload.sizeBytes, upload.sha256).fields()),
                )
                UploadCompletion.Completed(load(asset.id), replaced)
            }
        }

    suspend fun get(id: Long): Asset? = database.transaction {
        AssetTable.selectAll().where { AssetTable.id eq id }.singleOrNull()?.toAsset()
    }

    /**
     * The assets of the products the member holds a license of, by product and id, at most
     * [MEMBER_LIMIT]; each with the inputs of [AssetPolicy], so the caller decides once per asset with
     * [AssetCandidate.decision] and drops the hidden ones. Archived assets and assets without a file are not read.
     */
    suspend fun listFor(memberDiscordId: Long, productId: Long? = null): List<AssetCandidate> = database.transaction {
        val held = licenses.readOf(this, memberDiscordId, productId)
        if (held.isEmpty()) return@transaction emptyList()
        val assets = AssetTable.selectAll()
            .where {
                (AssetTable.productId inList held.map { it.productId }.toSet()) and AssetTable.archivedAt.isNull() and
                    AssetTable.objectKey.isNotNull()
            }
            .orderBy(AssetTable.productId to SortOrder.ASC, AssetTable.id to SortOrder.ASC)
            .limit(MEMBER_LIMIT)
            .map { it.toAsset() }
        candidates(memberDiscordId, assets)
    }

    /** The policy inputs of one asset for the member, whatever its state; null when it does not exist. */
    suspend fun candidate(memberDiscordId: Long, assetId: Long): AssetCandidate? = database.transaction {
        val asset = AssetTable.selectAll().where { AssetTable.id eq assetId }.singleOrNull()?.toAsset() ?: return@transaction null
        candidates(memberDiscordId, listOf(asset)).single()
    }

    /** Assets newest first with the number of live grants that open each. */
    suspend fun staffList(filter: AssetFilter): List<StaffAsset> = database.transaction {
        val assets = AssetTable.selectAll()
            .where {
                (filter.productId?.let { AssetTable.productId eq it } ?: Op.TRUE) and
                    (when (filter.archived) {
                        null -> Op.TRUE
                        true -> AssetTable.archivedAt.isNotNull()
                        false -> AssetTable.archivedAt.isNull()
                    }) and
                    (filter.before?.let { AssetTable.id less it } ?: Op.TRUE) and
                    (filter.assetId?.let { AssetTable.id eq it } ?: Op.TRUE) and
                    (filter.kind?.let { AssetTable.kind eq it.name } ?: Op.TRUE) and
                    (filter.access?.let { AssetTable.access eq it.name } ?: Op.TRUE)
            }
            .orderBy(AssetTable.id, SortOrder.DESC)
            .limit(filter.limit)
            .map { it.toAsset() }
        if (assets.isEmpty()) return@transaction emptyList()
        val total = AssetGrantTable.id.count()
        val live = AssetGrantTable.select(AssetGrantTable.productId, AssetGrantTable.assetId, AssetGrantTable.marketplace, total)
            .where { (AssetGrantTable.productId inList assets.map { it.productId }.toSet()) and AssetGrantTable.revokedAt.isNull() }
            .groupBy(AssetGrantTable.productId, AssetGrantTable.assetId, AssetGrantTable.marketplace)
            .map { Triple(it[AssetGrantTable.productId], it[AssetGrantTable.assetId], it[AssetGrantTable.marketplace]) to it[total] }
        assets.map { asset ->
            val count = live.sumOf { (scope, number) ->
                val (product, grantAsset, marketplace) = scope
                val opens = grantAsset == asset.id ||
                    (grantAsset == null && asset.access == AssetAccess.REVIEW_LOCKED && (marketplace == null || marketplace == asset.unlockMarketplace?.name))
                if (product == asset.productId && opens) number else 0L
            }
            StaffAsset(asset, count)
        }
    }

    private fun JdbcTransaction.candidates(memberDiscordId: Long, assets: List<Asset>): List<AssetCandidate> {
        if (assets.isEmpty()) return emptyList()
        val held = licenses.readOf(this, memberDiscordId)
        val live = grants.liveOf(this, memberDiscordId)
        val blocks = AssetAccessBlocks.read(this, memberDiscordId, clock.instant())
        return assets.map { asset ->
            AssetCandidate(
                asset = asset,
                licenses = held.filter { it.productId == asset.productId },
                hasGrant = live.any { it.covers(asset.productId, asset.id, asset.unlockMarketplace) },
                accessBlocked = blocks.blocks(asset.productId),
            )
        }
    }

    private fun JdbcTransaction.lock(id: Long): Asset? =
        AssetTable.selectAll().where { AssetTable.id eq id }.forUpdate().singleOrNull()?.toAsset()

    private fun JdbcTransaction.load(id: Long): Asset =
        AssetTable.selectAll().where { AssetTable.id eq id }.single().toAsset()

    private fun target(id: Long) = AuditTarget(AuditTargetKind.ASSET, id)

    private fun Asset.fields(): Map<String, String?> = mapOf(
        "product" to productId.toString(),
        "title" to title,
        "description" to description,
        "version" to version,
        "kind" to kind.name,
        "access" to access.name,
        "unlock_marketplace" to unlockMarketplace?.name,
    )

    private fun AssetFile.fields(): Map<String, String?> = mapOf("name" to name, "size" to sizeBytes.toString(), "sha256" to sha256)

    private fun ResultRow.toAsset(): Asset {
        val key = this[AssetTable.objectKey]
        val file = if (key == null) null else AssetFile(
            objectKey = key,
            name = checkNotNull(this[AssetTable.fileName]) { "Asset ${this[AssetTable.id]} has a key but no file name" },
            sizeBytes = checkNotNull(this[AssetTable.sizeBytes]) { "Asset ${this[AssetTable.id]} has a key but no size" },
            sha256 = checkNotNull(this[AssetTable.sha256]) { "Asset ${this[AssetTable.id]} has a key but no hash" },
        )
        return Asset(
            id = this[AssetTable.id],
            productId = this[AssetTable.productId],
            title = this[AssetTable.title],
            description = this[AssetTable.description],
            version = this[AssetTable.version],
            kind = AssetKind.valueOf(this[AssetTable.kind]),
            access = AssetAccess.valueOf(this[AssetTable.access]),
            unlockMarketplace = this[AssetTable.unlockMarketplace]?.let(Marketplace::valueOf),
            file = file,
            downloadCount = this[AssetTable.downloadCount],
            archivedAt = this[AssetTable.archivedAt]?.toInstant(),
            createdAt = this[AssetTable.createdAt].toInstant(),
            updatedAt = this[AssetTable.updatedAt].toInstant(),
        )
    }

    private fun ResultRow.toUpload() = AssetUpload(
        id = this[AssetUploadTable.id],
        assetId = this[AssetUploadTable.assetId],
        objectKey = this[AssetUploadTable.objectKey],
        fileName = this[AssetUploadTable.fileName],
        sizeBytes = this[AssetUploadTable.sizeBytes],
        sha256 = this[AssetUploadTable.sha256],
        contentType = this[AssetUploadTable.contentType],
        state = AssetUploadState.valueOf(this[AssetUploadTable.state]),
        expiresAt = this[AssetUploadTable.expiresAt].toInstant(),
    )

    companion object {
        /** Bounds what one member's listing reads. */
        const val MEMBER_LIMIT = 200

        private val CREATE = AuditAction("asset.create")
        private val UPDATE = AuditAction("asset.update")
        private val ARCHIVE = AuditAction("asset.archive")
        private val RESTORE = AuditAction("asset.restore")
        private val UPLOAD = AuditAction("asset.upload")
    }
}
