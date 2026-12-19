package gg.aquatic.bot.assets.grant

import gg.aquatic.bot.assets.AssetTable
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditAction
import gg.aquatic.bot.audit.AuditScope
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.audit.Snapshot
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.ProductTable
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.javatime.CurrentTimestampWithTimeZone
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

/**
 * Every write of unlock grants, audited with the asset as target (id 0 for a grant of a whole product). Nothing here reads
 * a review: the caller that confirmed one passes only the member, the product and the marketplace.
 */
class AssetGrants(
    private val database: Database,
    private val audited: AuditedTransactions,
) {
    /** [assetId] null unlocks every locked asset of the product; otherwise the asset must belong to [productId]. */
    suspend fun grantStaff(actor: Actor.Staff, reason: Reason, memberDiscordId: Long, productId: Long, assetId: Long?): GrantResult =
        audited.write(actor, reason) { scope ->
            insert(scope, memberDiscordId, productId, assetId, GrantSource.STAFF, null, scope.subject(actor.discordUserId), reason.text)
        }

    /** An unlock the bot made itself after a marketplace review of [marketplace] was confirmed; covers the product's assets locked to [marketplace], not those reserved for another one. */
    suspend fun grantFromReview(memberDiscordId: Long, productId: Long, marketplace: Marketplace): GrantResult =
        audited.write(MEMBER_ACTOR, REVIEW_REASON) { scope ->
            insert(scope, memberDiscordId, productId, null, GrantSource.MARKETPLACE_REVIEW, marketplace, null, null)
        }

    suspend fun revoke(actor: Actor.Staff, reason: Reason, grantId: Long): RevokeResult =
        audited.write(actor, reason) { scope ->
            scope.tx.run {
                val grant = AssetGrantTable.selectAll().where { AssetGrantTable.id eq grantId }.forUpdate().singleOrNull()?.toGrant()
                if (grant == null) {
                    scope.noChange()
                    return@run RevokeResult.Missing
                }
                if (grant.revoked) {
                    scope.noChange()
                    return@run RevokeResult.AlreadyRevoked
                }
                AssetGrantTable.update({ AssetGrantTable.id eq grantId }) {
                    it[revokedAt] = CurrentTimestampWithTimeZone
                    it[revokedBy] = scope.subject(actor.discordUserId)
                    it[revokeReason] = reason.text
                }
                scope.record(
                    REVOKE,
                    target(grant.assetId),
                    before = Snapshot(fields(grant, scope) + ("revoked" to "false")),
                    after = Snapshot(fields(grant, scope) + ("revoked" to "true")),
                    affected = grant.memberDiscordId,
                )
                RevokeResult.Revoked(AssetGrantTable.selectAll().where { AssetGrantTable.id eq grantId }.single().toGrant())
            }
        }

    /** Whether a live grant opens [assetId] of [productId], reserved for [unlockMarketplace], for the member. */
    suspend fun has(memberDiscordId: Long, productId: Long, assetId: Long, unlockMarketplace: Marketplace?): Boolean = database.transaction {
        liveOf(this, memberDiscordId).any { it.covers(productId, assetId, unlockMarketplace) }
    }

    /** The live grants of the member, for the transaction the caller reads in. */
    fun liveOf(tx: JdbcTransaction, memberDiscordId: Long): List<AssetGrant> = tx.run {
        AssetGrantTable.selectAll()
            .where { (AssetGrantTable.memberDiscordId eq memberDiscordId) and AssetGrantTable.revokedAt.isNull() }
            .map { it.toGrant() }
    }

    suspend fun search(filter: GrantFilter): List<AssetGrant> = database.transaction {
        AssetGrantTable.selectAll()
            .where {
                (filter.memberDiscordId?.let { AssetGrantTable.memberDiscordId eq it } ?: Op.TRUE) and
                    (filter.productId?.let { AssetGrantTable.productId eq it } ?: Op.TRUE) and
                    (filter.assetId?.let { AssetGrantTable.assetId eq it } ?: Op.TRUE) and
                    (if (filter.includeRevoked) Op.TRUE else AssetGrantTable.revokedAt.isNull()) and
                    (filter.before?.let { AssetGrantTable.id less it } ?: Op.TRUE)
            }
            .orderBy(AssetGrantTable.id, SortOrder.DESC)
            .limit(filter.limit)
            .map { it.toGrant() }
    }

    private fun insert(
        scope: AuditScope,
        memberDiscordId: Long,
        productId: Long,
        assetId: Long?,
        source: GrantSource,
        marketplace: Marketplace?,
        grantedBy: Long?,
        reasonText: String?,
    ): GrantResult = scope.tx.run {
        if (ProductTable.selectAll().where { ProductTable.id eq productId }.none()) {
            scope.noChange()
            return@run GrantResult.ProductMissing
        }
        if (assetId != null && AssetTable.selectAll().where { (AssetTable.id eq assetId) and (AssetTable.productId eq productId) }.none()) {
            scope.noChange()
            return@run GrantResult.AssetMismatch
        }
        val stored = AssetGrantTable.insertIgnore {
            it[AssetGrantTable.memberDiscordId] = memberDiscordId
            it[AssetGrantTable.productId] = productId
            it[AssetGrantTable.assetId] = assetId
            it[origin] = source.name
            it[AssetGrantTable.marketplace] = marketplace?.name
            it[AssetGrantTable.grantedBy] = grantedBy
            it[AssetGrantTable.reason] = reasonText
        }
        if (stored.insertedCount == 0) {
            scope.noChange()
            return@run GrantResult.AlreadyGranted
        }
        val grant = AssetGrantTable.selectAll().where { AssetGrantTable.id eq stored[AssetGrantTable.id] }.single().toGrant()
        scope.record(
            if (source == GrantSource.STAFF) GRANT else UNLOCK,
            target(assetId),
            after = Snapshot(fields(grant, scope) + ("revoked" to "false")),
            affected = memberDiscordId,
        )
        GrantResult.Granted(grant)
    }

    private fun fields(grant: AssetGrant, scope: AuditScope): Map<String, String?> = mapOf(
        "member" to scope.pseudonym(grant.memberDiscordId),
        "product" to grant.productId.toString(),
        "asset" to grant.assetId?.toString(),
        "source" to grant.source.name,
        "marketplace" to grant.marketplace?.name,
    )

    private fun target(assetId: Long?) = AuditTarget(AuditTargetKind.ASSET, assetId ?: 0L)

    private fun ResultRow.toGrant() = AssetGrant(
        id = this[AssetGrantTable.id],
        memberDiscordId = this[AssetGrantTable.memberDiscordId],
        productId = this[AssetGrantTable.productId],
        assetId = this[AssetGrantTable.assetId],
        source = GrantSource.valueOf(this[AssetGrantTable.origin]),
        marketplace = this[AssetGrantTable.marketplace]?.let(Marketplace::valueOf),
        grantedAt = this[AssetGrantTable.grantedAt].toInstant(),
        reason = this[AssetGrantTable.reason],
        revokedAt = this[AssetGrantTable.revokedAt]?.toInstant(),
    )

    private companion object {
        val GRANT = AuditAction("asset.grant")
        val REVOKE = AuditAction("asset.revoke_grant")
        val UNLOCK = AuditAction("asset.unlock")
        val MEMBER_ACTOR = Actor.System("verify")
        val REVIEW_REASON = checkNotNull(Reason.parse("marketplace review confirmed"))
    }
}
