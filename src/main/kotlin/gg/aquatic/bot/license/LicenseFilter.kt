package gg.aquatic.bot.license

import java.time.Instant

/** Every field that is set narrows the list; [expiresBefore] never matches a license without an expiry. */
data class LicenseFilter(
    val productId: Long? = null,
    val state: LicenseState? = null,
    val holderDiscordId: Long? = null,
    val expiresBefore: Instant? = null,
)
