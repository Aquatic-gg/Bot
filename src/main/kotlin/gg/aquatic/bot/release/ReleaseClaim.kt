package gg.aquatic.bot.release

import java.time.Instant

/** One release of one product that is to be announced, with the text to post (already sanitised and shortened). */
data class ReleaseClaim(
    val productId: Long,
    val tag: String,
    val deliveryId: String?,
    val title: String,
    val body: String,
    val url: String?,
    val publishedAt: Instant,
    val claimedAt: Instant,
    val status: ReleaseClaimStatus = ReleaseClaimStatus.PENDING,
    val attempts: Int = 0,
)
