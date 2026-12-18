package gg.aquatic.bot.license

import java.time.Instant

/** A license as a staff list shows it; [holderDiscordId] is null once the holder was erased. */
data class ListedLicense(
    val id: Long,
    val productId: Long,
    val holderDiscordId: Long?,
    val source: LicenseSource,
    val status: LicenseStatus,
    val expiresAt: Instant?,
    val staffSuspended: Boolean,
) {
    fun state(now: Instant): LicenseState = LicenseState.of(status, staffSuspended, expiresAt, now)
}
