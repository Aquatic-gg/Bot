package gg.aquatic.bot.release

import java.time.Instant

/** [ReleaseClaims] in memory; every call is atomic like a single SQL statement. */
class InMemoryReleaseClaims : ReleaseClaims {
    private val lock = Any()
    private val rows = LinkedHashMap<Pair<Long, String>, ReleaseClaim>()
    private val messages = HashMap<Pair<Long, String>, Long>()

    override suspend fun claim(claim: ReleaseClaim): Boolean = synchronized(lock) {
        if (existing(claim.productId, claim.tag) != null) return false
        rows[claim.productId to claim.tag] = claim.copy(status = ReleaseClaimStatus.PENDING, attempts = 0)
        true
    }

    override suspend fun find(productId: Long, tag: String): ReleaseClaim? = synchronized(lock) {
        val spellings = ReleaseTag.spellings(tag).mapNotNull { rows[productId to it] }.sortedBy { it.claimedAt }
        spellings.firstOrNull { it.status == ReleaseClaimStatus.POSTED } ?: spellings.firstOrNull()
    }

    /** Stores a pending row as the table held it before two spellings of a tag became one release, beside the other spelling. */
    fun legacy(claim: ReleaseClaim) = synchronized(lock) {
        rows[claim.productId to claim.tag] = claim.copy(status = ReleaseClaimStatus.PENDING, attempts = 0)
    }

    private fun existing(productId: Long, tag: String): Pair<Long, String>? =
        ReleaseTag.spellings(tag).map { productId to it }.firstOrNull { it in rows }

    override suspend fun markPosted(productId: Long, tag: String, messageId: Long, at: Instant): Boolean = synchronized(lock) {
        val key = productId to tag
        val row = rows[key]?.takeIf { it.status == ReleaseClaimStatus.PENDING } ?: return false
        rows[key] = row.copy(status = ReleaseClaimStatus.POSTED)
        messages[key] = messageId
        true
    }

    override suspend fun markFailed(productId: Long, tag: String): Int? = synchronized(lock) {
        val key = productId to tag
        val row = rows[key]?.takeIf { it.status == ReleaseClaimStatus.PENDING } ?: return null
        rows[key] = row.copy(attempts = row.attempts + 1)
        row.attempts + 1
    }

    override suspend fun markDropped(productId: Long, tag: String) = synchronized(lock) {
        val key = productId to tag
        rows[key]?.takeIf { it.status == ReleaseClaimStatus.PENDING }?.let { rows[key] = it.copy(status = ReleaseClaimStatus.DROPPED) }
        Unit
    }

    override suspend fun pending(claimedBefore: Instant, maxAttempts: Int): List<ReleaseClaim> = synchronized(lock) {
        rows.values.filter { it.status == ReleaseClaimStatus.PENDING && it.attempts < maxAttempts && it.claimedAt.isBefore(claimedBefore) }
            .sortedBy { it.claimedAt }
    }

    fun messageOf(productId: Long, tag: String): Long? = synchronized(lock) { messages[productId to tag] }
}
