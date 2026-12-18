package gg.aquatic.bot.release

import java.time.Instant

/** The claims of announced releases; the key is (product, tag), so the first claim for a release is the only one that wins. */
interface ReleaseClaims {
    /** True for the caller that stored the claim, false when the release was claimed before (whatever its state). */
    suspend fun claim(claim: ReleaseClaim): Boolean

    /**
     * The claim of the release, whichever spelling of [tag] it is stored under. Rows older than the rule that `v1.2.0` and
     * `1.2.0` are one release can hold both spellings: the posted one is the claim then, otherwise the oldest.
     */
    suspend fun find(productId: Long, tag: String): ReleaseClaim?

    /** Marks a pending claim posted; false when it was not pending any more. */
    suspend fun markPosted(productId: Long, tag: String, messageId: Long, at: Instant): Boolean

    /** Counts one failed attempt on a pending claim and returns the attempts so far; null when the claim is not pending. */
    suspend fun markFailed(productId: Long, tag: String): Int?

    suspend fun markDropped(productId: Long, tag: String)

    /** Pending claims made before [claimedBefore] with fewer than [maxAttempts] failed attempts, oldest first. */
    suspend fun pending(claimedBefore: Instant, maxAttempts: Int): List<ReleaseClaim>
}
