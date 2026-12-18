package gg.aquatic.bot.release

import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.product.ProductTable
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Instant
import java.time.ZoneOffset

/** [ReleaseClaims] in the release_claims table; the primary key makes the claim a single atomic insert. */
class DatabaseReleaseClaims(private val database: Database) : ReleaseClaims {
    // The product row lock serialises claims of one product, so v1.2.0 and 1.2.0 arriving together cannot both insert; the
    // key stays the tag as sent, because rows older than the normalisation are keyed that way.
    override suspend fun claim(claim: ReleaseClaim): Boolean = database.transaction {
        ProductTable.selectAll().where { ProductTable.id eq claim.productId }.forUpdate().any()
        if (ReleaseClaimTable.selectAll().where { sameRelease(claim.productId, claim.tag) }.any()) return@transaction false
        ReleaseClaimTable.insertIgnore {
            it[productId] = claim.productId
            it[tag] = claim.tag
            it[deliveryId] = claim.deliveryId
            it[title] = claim.title
            it[body] = claim.body
            it[url] = claim.url
            it[publishedAt] = claim.publishedAt.atOffset(ZoneOffset.UTC)
            it[status] = ReleaseClaimStatus.PENDING.name
            it[attempts] = 0
            it[claimedAt] = claim.claimedAt.atOffset(ZoneOffset.UTC)
        }.insertedCount > 0
    }

    override suspend fun find(productId: Long, tag: String): ReleaseClaim? = database.transaction {
        val spellings = ReleaseClaimTable.selectAll().where { sameRelease(productId, tag) }.orderBy(ReleaseClaimTable.claimedAt, SortOrder.ASC).map { it.toClaim() }
        spellings.firstOrNull { it.status == ReleaseClaimStatus.POSTED } ?: spellings.firstOrNull()
    }

    override suspend fun markPosted(productId: Long, tag: String, messageId: Long, at: Instant): Boolean = database.transaction {
        ReleaseClaimTable.update({ key(productId, tag) and pending() }) {
            it[status] = ReleaseClaimStatus.POSTED.name
            it[ReleaseClaimTable.messageId] = messageId
            it[postedAt] = at.atOffset(ZoneOffset.UTC)
        } > 0
    }

    override suspend fun markFailed(productId: Long, tag: String): Int? = database.transaction {
        ReleaseClaimTable.update({ key(productId, tag) and pending() }) {
            it[attempts] = attempts + 1
        }
        ReleaseClaimTable.selectAll().where { key(productId, tag) and pending() }.singleOrNull()?.get(ReleaseClaimTable.attempts)
    }

    override suspend fun markDropped(productId: Long, tag: String) {
        database.transaction {
            ReleaseClaimTable.update({ key(productId, tag) and pending() }) { it[status] = ReleaseClaimStatus.DROPPED.name }
        }
    }

    override suspend fun pending(claimedBefore: Instant, maxAttempts: Int): List<ReleaseClaim> = database.transaction {
        ReleaseClaimTable.selectAll()
            .where { pending() and (ReleaseClaimTable.attempts less maxAttempts) and (ReleaseClaimTable.claimedAt less claimedBefore.atOffset(ZoneOffset.UTC)) }
            .orderBy(ReleaseClaimTable.claimedAt, SortOrder.ASC)
            .map { it.toClaim() }
    }

    private fun sameRelease(productId: Long, tag: String): Op<Boolean> =
        (ReleaseClaimTable.productId eq productId) and (ReleaseClaimTable.tag inList ReleaseTag.spellings(tag))

    private fun key(productId: Long, tag: String): Op<Boolean> =
        (ReleaseClaimTable.productId eq productId) and (ReleaseClaimTable.tag eq tag)

    private fun pending(): Op<Boolean> = ReleaseClaimTable.status eq ReleaseClaimStatus.PENDING.name

    private fun ResultRow.toClaim() = ReleaseClaim(
        productId = this[ReleaseClaimTable.productId],
        tag = this[ReleaseClaimTable.tag],
        deliveryId = this[ReleaseClaimTable.deliveryId],
        title = this[ReleaseClaimTable.title],
        body = this[ReleaseClaimTable.body],
        url = this[ReleaseClaimTable.url],
        publishedAt = this[ReleaseClaimTable.publishedAt].toInstant(),
        claimedAt = this[ReleaseClaimTable.claimedAt].toInstant(),
        status = ReleaseClaimStatus.valueOf(this[ReleaseClaimTable.status]),
        attempts = this[ReleaseClaimTable.attempts],
    )
}
