package gg.aquatic.bot.marketplace.version

import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.product.Marketplace
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * The stored latest version of each listing. A write is one transaction that locks the listing's row, so the job and a staff
 * refresh take turns; a write older than the stored attempt is dropped, and a row read for another resource than the new one
 * starts over, so the value of a replaced listing is never carried to the new one.
 */
class MarketplaceVersionStore(private val database: Database) : VersionRecords {
    /**
     * Stores [read] for the listing of [productId] on [marketplace] with [resourceId], attempted at [at]. A [VersionRead.Found]
     * replaces the value; a [VersionRead.Failed] keeps the last good value of the same resource and records the failure. A
     * [VersionRead.RateLimited] is no attempt and writes nothing. Answers whether the stored row changed.
     */
    override suspend fun record(productId: Long, marketplace: Marketplace, resourceId: String, read: VersionRead, at: Instant): Boolean {
        if (read is VersionRead.RateLimited) return false
        return database.transaction {
            val key = (MarketplaceVersionTable.productId eq productId) and (MarketplaceVersionTable.marketplace eq marketplace.name)
            MarketplaceVersionTable.insertIgnore {
                it[MarketplaceVersionTable.productId] = productId
                it[MarketplaceVersionTable.marketplace] = marketplace.name
                it[MarketplaceVersionTable.resourceId] = resourceId
                it[attemptedAt] = at.utc()
            }
            val stored = MarketplaceVersionTable.selectAll().where { key }.forUpdate().single()
            if (stored[MarketplaceVersionTable.attemptedAt].toInstant() > at) return@transaction false
            val sameResource = stored[MarketplaceVersionTable.resourceId] == resourceId
            MarketplaceVersionTable.update({ key }) {
                it[MarketplaceVersionTable.resourceId] = resourceId
                it[attemptedAt] = at.utc()
                when (read) {
                    is VersionRead.Found -> {
                        it[version] = read.version
                        it[releasedAt] = read.releasedAt?.utc()
                        it[checkedAt] = at.utc()
                        it[failure] = null
                    }
                    is VersionRead.Failed -> {
                        it[failure] = read.code.take(MAX_FAILURE)
                        if (!sameResource) {
                            it[version] = null
                            it[releasedAt] = null
                            it[checkedAt] = null
                        }
                    }
                    is VersionRead.RateLimited -> Unit
                }
            }
            true
        }
    }

    /** Every stored row, for the public catalog. */
    override suspend fun all(): List<MarketplaceVersion> = database.transaction {
        MarketplaceVersionTable.selectAll().map { it.toVersion() }
    }

    /** Deletes the rows whose listing is not in [live] any more; answers how many went. */
    override suspend fun prune(live: Set<Pair<Long, Marketplace>>): Int = database.transaction {
        val gone = MarketplaceVersionTable.selectAll()
            .map { it[MarketplaceVersionTable.productId] to Marketplace.valueOf(it[MarketplaceVersionTable.marketplace]) }
            .filter { it !in live }
        for ((productId, marketplace) in gone) {
            MarketplaceVersionTable.deleteWhere {
                (MarketplaceVersionTable.productId eq productId) and (MarketplaceVersionTable.marketplace eq marketplace.name)
            }
        }
        gone.size
    }

    private fun Instant.utc(): OffsetDateTime = atOffset(ZoneOffset.UTC)

    private fun ResultRow.toVersion() = MarketplaceVersion(
        productId = this[MarketplaceVersionTable.productId],
        marketplace = Marketplace.valueOf(this[MarketplaceVersionTable.marketplace]),
        resourceId = this[MarketplaceVersionTable.resourceId],
        version = this[MarketplaceVersionTable.version],
        releasedAt = this[MarketplaceVersionTable.releasedAt]?.toInstant(),
        checkedAt = this[MarketplaceVersionTable.checkedAt]?.toInstant(),
        attemptedAt = this[MarketplaceVersionTable.attemptedAt].toInstant(),
        failure = this[MarketplaceVersionTable.failure],
    )

    private companion object {
        const val MAX_FAILURE = 32
    }
}
