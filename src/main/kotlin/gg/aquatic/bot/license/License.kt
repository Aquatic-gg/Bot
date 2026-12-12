package gg.aquatic.bot.license

import java.time.Instant

data class License(
    val id: Long,
    val productId: Long,
    val holderDiscordId: Long,
    val source: LicenseSource,
    val status: LicenseStatus,
    val expiresAt: Instant?,
    val staffSuspended: Boolean,
) {
    /** Whether the license gives its holder the product at [now]; the product's own status plays no part. */
    fun grants(now: Instant): Boolean =
        status == LicenseStatus.ACTIVE && !staffSuspended && (expiresAt == null || expiresAt.isAfter(now))
}
